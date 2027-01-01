package org.scalawiki.util

import org.scalawiki.dto.MwException
import org.slf4j.Logger

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.{ConcurrentHashMap, ConcurrentLinkedQueue, TimeoutException}

import scala.concurrent.duration._
import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.jdk.CollectionConverters._
import scala.util.Failure
import scala.util.control.NonFatal

/** Process-wide gate and registry for "outbound wiki write" operations (page
  * edits, file uploads).
  *
  * The WLX statistics engine fans out dozens of `bot.page(...).edit(...)` calls
  * whose `Future` results are simply discarded by their callers ("fire and
  * forget"). Without the watcher two things go wrong silently:
  *   - a failed edit is never observed, so nothing says a report didn't publish;
  *   - `main` has no idea when the writes are actually finished, so the process
  *     exits too early, and the edits in flight and in the queue are lost: no
  *     thread of a bot keeps the process alive.
  *
  * Once [[enable]] has been called, [[submit]] runs each write through a small
  * concurrency gate, logs any failure, and
  * [[awaitQuiescence]] blocks until the queue has drained. Disabled by default,
  * so for library and test users a write starts at once and is not tracked.
  */
object WriteWatcher {

  /** Max writes handed to the bots at once while enabled. The bot of a wiki sends
    * its writes one after another, so more of them here are not sent faster; the
    * next one is only ready when its turn comes, and wikis do not wait for each
    * other. Override with `-Dscalawiki.write.maxConcurrent=N`. */
  private val maxConcurrent: Int =
    sys.props.get("scalawiki.write.maxConcurrent").flatMap(s => scala.util.Try(s.toInt).toOption).filter(_ > 0).getOrElse(4)

  /** How long [[awaitQuiescence]] waits at most, unless told otherwise. */
  val HardLimit: FiniteDuration = 3.hours

  @volatile private var enabled = false
  @volatile private var logger: Option[Logger] = None

  private val queue = new ConcurrentLinkedQueue[() => Unit]()

  /** Number of writes actually in flight (a queued write is not counted until
    * [[drain]] starts it). Guarded by [[lock]]: the queue `poll` that hands out a
    * slot and the decrement when a write finishes both happen while holding it,
    * so a write can never sit in the queue with a slot free. */
  private val lock = new Object
  private var running = 0

  private val seq = new AtomicLong(0L)
  private val started = new AtomicLong(0L)
  private val completed = new AtomicLong(0L)
  private val failures = new ConcurrentHashMap[Long, (String, Throwable)]()

  /** The descriptions of the writes that have not ended, queued or in flight, by their number. */
  private val unfinished = new ConcurrentHashMap[Long, String]()

  /** Start gating and tracking wiki writes. `log`, if given, receives failure
    * and summary messages; otherwise they go to stderr. */
  def enable(log: Logger = null): Unit = {
    enabled = true
    logger = Option(log)
  }

  def isEnabled: Boolean = enabled

  /** Disable tracking and forget all recorded state (drops anything queued).
    * Only useful for tests, to undo an [[enable]]. */
  def reset(): Unit = {
    enabled = false
    logger = None
    queue.clear()
    lock.synchronized { running = 0 }
    failures.clear()
    unfinished.clear()
    seq.set(0L)
    started.set(0L)
    completed.set(0L)
  }

  /** Run `op` as a tracked wiki write described by `desc`.
    *
    * When enabled the call is queued and only started once fewer than
    * [[maxConcurrent]] writes are in flight; the returned future still completes
    * with `op`'s result (or failure). When disabled `op` runs immediately.
    *
    * `benign` classifies a failure the caller expects and handles itself (an
    * edit conflict that [[org.scalawiki.edit.PageUpdater]] resolves by re-reading
    * and retrying, say). Such a failure still propagates through the returned
    * future, but it is not counted or logged as a dropped write, so a run where
    * every page ultimately published is not reported as `INCOMPLETE`.
    */
  def submit[T](
      desc: => String,
      benign: Throwable => Boolean = _ => false
  )(op: () => Future[T])(implicit ec: ExecutionContext): Future[T] = {
    if (!enabled) {
      return try op()
      catch { case NonFatal(e) => Future.failed(e) }
    }

    val id = seq.incrementAndGet()
    val d =
      try desc
      catch { case _: Throwable => "wiki write" }
    val promise = Promise[T]()
    started.incrementAndGet()
    unfinished.put(id, d)
    queue.add(() => runTask(id, d, benign, op, promise))
    drain()
    promise.future
  }

  /** Back-compat helper for an already-started future. Prefer [[submit]], which
    * also throttles. */
  def register[T](
      desc: => String
  )(future: Future[T])(implicit ec: ExecutionContext): Future[T] =
    submit(desc)(() => future)

  /** Start queued writes until [[maxConcurrent]] are in flight.
    *
    * The `poll` that takes a write off the queue and the `running` bump that
    * reserves its slot happen together under [[lock]]; every completion likewise
    * decrements `running` under `lock` and then calls `drain` again. So a write
    * enqueued concurrently with a `drain` that finds every slot busy is always
    * picked up by the next completing write — it can't be stranded in the queue
    * while a slot sits free, where [[awaitQuiescence]] would wait for it in vain.
    *
    * Each write is started (`op()` invoked) outside the lock. */
  private def drain()(implicit ec: ExecutionContext): Unit = {
    var next: () => Unit = null
    while ({
      next = lock.synchronized {
        if (running >= maxConcurrent) null
        else
          queue.poll() match {
            case null => null
            case task =>
              running += 1
              task
          }
      }
      if (next != null) next()
      next != null
    }) ()
  }

  private def runTask[T](
      id: Long,
      desc: String,
      benign: Throwable => Boolean,
      op: () => Future[T],
      promise: Promise[T]
  )(implicit ec: ExecutionContext): Unit = {
    // `drain` has already reserved the running slot.
    val fut =
      try op()
      catch { case NonFatal(e) => Future.failed[T](e) }
    fut.onComplete { result =>
      lock.synchronized { running -= 1 }
      completed.incrementAndGet()
      result match {
        case Failure(e) if benign(e) =>
          // Expected, caller-handled failure (e.g. an edit conflict that
          // PageUpdater resolves by re-reading and retrying). Not a dropped
          // write, so don't record it; just note it quietly.
          logger.foreach(
            _.info(s"wiki write rejected, caller will retry: $desc: ${e.getMessage}")
          )
        case Failure(e) =>
          failures.put(id, (desc, e))
          logFailure(desc, e)
        case _ =>
      }
      unfinished.remove(id)
      promise.complete(result)
      drain()
    }
  }

  /** One line for what the wiki refuses now and then ([[MwException.expected]]), and the stack
    * trace too for any other failure.
    */
  private def logFailure(desc: String, failure: Throwable): Unit = {
    val (line, trace) = failure match {
      case e: MwException if e.expected => (s"wiki write failed: $desc: ${e.line}", None)
      case e                            => (s"wiki write failed: $desc", Some(e))
    }
    logger match {
      case Some(l) => trace.fold(l.error(line))(l.error(line, _))
      case None =>
        Console.err.println(s"[WriteWatcher] $line")
        trace.foreach(_.printStackTrace())
    }
  }

  /** (description, throwable) for every write that has failed so far, excluding
    * failures the caller flagged as `benign` in [[submit]] (edit conflicts it
    * retries itself). A non-benign failure the caller happens to retry by hand
    * still shows up here for its failed attempt. */
  def recordedFailures: Seq[(String, Throwable)] =
    failures.values().asScala.toVector

  def inFlightCount: Int = lock.synchronized(running) + queue.size()

  def completedCount: Long = completed.get()

  /** Total writes ever handed to [[submit]] (queued, running, and finished).
    * Grows if writes are spawned from earlier writes' completion callbacks. */
  def submittedCount: Long = started.get()

  /** Block until the write queue has been empty and idle for `settle`, or until
    * `hardLimit` elapses, whichever comes first. Writes spawned from the
    * completion callback of an earlier write are still picked up as long as they
    * start within the `settle` window.
    *
    * @return the failures so far, then, when `hardLimit` ended the wait, a
    *         `TimeoutException` for each write that has not ended: it is lost if
    *         the process exits now.
    */
  def awaitQuiescence(
      settle: FiniteDuration = 3.seconds,
      hardLimit: Duration = HardLimit,
      pollInterval: FiniteDuration = 200.millis,
      onProgress: (Long, Long) => Unit = (_, _) => ()
  ): Seq[(String, Throwable)] = {
    if (!enabled) return Nil

    // (completed, submitted) on every poll, so a caller can render a progress
    // bar for the publish phase. `submitted` may still climb as retries queue.
    def reportProgress(): Unit =
      try onProgress(completed.get(), started.get())
      catch { case NonFatal(_) => }
    reportProgress()

    val deadlineNanos = hardLimit match {
      case f: FiniteDuration => System.nanoTime() + f.toNanos
      case _                 => Long.MaxValue
    }

    var lastCompleted = completed.get()
    var quietSinceNanos = if (inFlightCount == 0) System.nanoTime() else Long.MinValue
    var done = false
    var timedOut = false

    while (!done) {
      reportProgress()
      val now = System.nanoTime()
      val idle = inFlightCount == 0
      val doneNow = completed.get()

      if (idle && doneNow == lastCompleted) {
        if (quietSinceNanos == Long.MinValue) quietSinceNanos = now
        if (now - quietSinceNanos >= settle.toNanos) done = true
      } else {
        quietSinceNanos = Long.MinValue
        lastCompleted = doneNow
      }

      if (!done && now >= deadlineNanos) {
        done = true
        timedOut = true
      }
      if (!done) Thread.sleep(pollInterval.toMillis)
    }

    // Before the failures: a write that fails meanwhile is then in one of the two at least.
    val late = if (timedOut) unfinished.asScala.toMap else Map.empty[Long, String]
    val failed = failures.asScala.toMap
    val lost = (late -- failed.keySet).toVector.sortBy { case (id, _) => id }.map {
      case (_, desc) => desc -> new TimeoutException(s"not finished within $hardLimit")
    }

    if (lost.nonEmpty)
      emit(warn = true, s"gave up waiting after $hardLimit with ${lost.size} write(s) not finished")
    emit(
      warn = failed.nonEmpty,
      s"wiki writes finished: ${completed.get()} completed, ${failed.size} failed"
    )
    failed.values.toVector ++ lost
  }

  private def emit(warn: Boolean, msg: String): Unit =
    logger match {
      case Some(l) => if (warn) l.warn(msg) else l.info(msg)
      case None    => Console.err.println(s"[WriteWatcher] $msg")
    }
}
