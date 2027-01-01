package org.scalawiki.util

import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal
import scala.util.{Failure, Success, Try}

/** Work on many things where the failure of one must not end the others, as when a program saves
  * pages: `Future.sequence` fails at the first failure, and a program that then ends takes the
  * requests in flight and in the queue with it.
  */
object Settled {

  /** Does the work for each item; completes, and never fails, when all of it has ended.
    *
    * @return
    *   each item with what became of it, in the order of the items
    */
  def traverse[A, B](items: Iterable[A])(work: A => Future[B])(implicit
      ec: ExecutionContext
  ): Future[Seq[(A, Try[B])]] =
    Future.traverse(items.toSeq) { item =>
      val done = try work(item) catch { case NonFatal(e) => Future.failed(e) }
      done.transform(result => Success(item -> result))
    }

  /** Prints each failure with its item.
    *
    * @return
    *   the exit status of a program that did this work: 1 if any of it failed, else 0
    */
  def report[A](results: Seq[(A, Try[Any])]): Int = {
    val failures = results.collect { case (item, Failure(error)) => item -> error }
    failures.foreach { case (item, error) => println(s"$item: $error") }
    if (failures.isEmpty) 0 else 1
  }
}
