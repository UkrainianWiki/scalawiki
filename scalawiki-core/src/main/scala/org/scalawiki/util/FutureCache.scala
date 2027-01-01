package org.scalawiki.util

import java.util.concurrent.ConcurrentHashMap
import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal

/** An unbounded cache of values that are still being made or already made, safe
  * for many threads. A value that fails is not kept.
  */
final class FutureCache[K, V] {

  private val entries = new ConcurrentHashMap[K, Future[V]]()

  /** The value of `key`; if there is none, `genValue` makes it. Threads asking
    * for one key at once get the same value, and `genValue` runs once.
    */
  def apply(key: K, genValue: () => Future[V])(implicit ec: ExecutionContext): Future[V] = {
    // in the map before genValue runs, so that no one else starts it
    val promise = Promise[V]()
    val present = entries.putIfAbsent(key, promise.future)
    if (present != null) present
    else {
      val value =
        try genValue()
        catch {
          case NonFatal(e) => Future.failed(e)
          case fatal: Throwable =>
            // whoever waits for the entry must not wait for ever
            entries.remove(key, promise.future)
            promise.failure(fatal)
            throw fatal
        }
      settle(key, promise, value)
    }
  }

  def get(key: K): Option[Future[V]] = Option(entries.get(key))

  /** Replaces the value of `key`; returns the future that is kept. */
  def put(key: K, value: Future[V])(implicit ec: ExecutionContext): Future[V] = {
    val promise = Promise[V]()
    entries.put(key, promise.future)
    settle(key, promise, value)
  }

  def remove(key: K): Unit = {
    entries.remove(key)
    ()
  }

  def clear(): Unit = entries.clear()

  def keys: Set[K] = entries.keySet.asScala.toSet

  def size: Int = entries.size

  private def settle(key: K, promise: Promise[V], value: Future[V])(implicit
      ec: ExecutionContext
  ): Future[V] = {
    value.onComplete { result =>
      // removed before anyone sees the failure; only this entry, not a newer one
      if (result.isFailure) entries.remove(key, promise.future)
      promise.complete(result)
    }
    promise.future
  }
}
