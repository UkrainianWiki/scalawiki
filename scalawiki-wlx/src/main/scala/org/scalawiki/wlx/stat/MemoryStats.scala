package org.scalawiki.wlx.stat

import com.sun.management.GarbageCollectionNotificationInfo
import org.slf4j.LoggerFactory

import java.lang.management.{ManagementFactory, MemoryType, MemoryUsage}
import java.nio.file.{Files, Paths}
import java.util.concurrent.atomic.AtomicLong
import javax.management.openmbean.CompositeData
import javax.management.{Notification, NotificationEmitter, NotificationListener}
import scala.jdk.CollectionConverters._
import scala.util.Try

/** Tracks the JVM's memory use over a run and sums it up in one line, so an
  * unattended (e.g. server) run records how much memory it actually needed.
  *
  * Heap usage is taken from GC notifications: the heap just before a
  * collection approximates the peak; the heap just after one bounds what the
  * run really retained (an upper bound - a young collection leaves old
  * garbage behind). Size `-Xmx` from "max after GC" plus headroom.
  *
  * G1's concurrent-cycle pauses (remark, cleanup) do not count as "after GC":
  * they leave the young generation as full as they found it, so the heap after
  * one can be close to the limit whatever the run retains. JDK 20+ reports them
  * as notifications of their own (the `G1 Concurrent GC` bean); JDK 17 does not.
  */
object MemoryStats {

  private val logger = LoggerFactory.getLogger(getClass)

  private val peakBeforeGc = new AtomicLong(0L)
  private val maxAfterGc = new AtomicLong(0L)
  @volatile private var installed = false

  private lazy val heapPools: Set[String] =
    ManagementFactory.getMemoryPoolMXBeans.asScala.filter(_.getType == MemoryType.HEAP).map(_.getName).toSet

  /** Start listening for GC events. Idempotent. */
  def install(): Unit = synchronized {
    if (!installed) {
      installed = true
      val listener = new NotificationListener {
        override def handleNotification(n: Notification, handback: Any): Unit =
          if (n.getType == GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION) {
            val info = GarbageCollectionNotificationInfo.from(n.getUserData.asInstanceOf[CompositeData])
            val gc = info.getGcInfo
            val s = sample(
              info.getGcName,
              info.getGcAction,
              heapUsed(gc.getMemoryUsageBeforeGc),
              heapUsed(gc.getMemoryUsageAfterGc)
            )
            peakBeforeGc.accumulateAndGet(s.used, (a, b) => math.max(a, b))
            maxAfterGc.accumulateAndGet(s.afterGc, (a, b) => math.max(a, b))
          }
      }
      ManagementFactory.getGarbageCollectorMXBeans.asScala.foreach {
        case emitter: NotificationEmitter => emitter.addNotificationListener(listener, null, null)
        case _                            =>
      }
    }
  }

  /** What one GC notification adds: `used` to the heap peak, `afterGc` to "max
    * after GC" (0: nothing).
    */
  private[stat] case class Sample(used: Long, afterGc: Long)

  private val ConcurrentPause = "end of concurrent GC pause"

  private[stat] def sample(gcName: String, gcAction: String, before: Long, after: Long): Sample =
    Sample(used = before, afterGc = if (gcAction == ConcurrentPause) 0L else after)

  private def heapUsed(usage: java.util.Map[String, MemoryUsage]): Long =
    usage.asScala.iterator.collect { case (pool, u) if heapPools.contains(pool) => u.getUsed }.sum

  /** e.g. `Memory: heap peak 2860 MB, max after GC 2587 MB, limit 4060 MB
    * (committed 3588 MB); GC: 94 collections, 6.1 s, process peak RSS 3900 MB`.
    * The RSS part is only available on Linux. */
  def summary(): String = {
    val heap = ManagementFactory.getMemoryMXBean.getHeapMemoryUsage
    val gcs = ManagementFactory.getGarbageCollectorMXBeans.asScala.toSeq
    val gcCount = gcs.map(_.getCollectionCount).filter(_ >= 0).sum
    val gcMillis = gcs.map(_.getCollectionTime).filter(_ >= 0).sum
    val peak = math.max(peakBeforeGc.get, heap.getUsed)
    val rss = peakRss.fold("")(bytes => s", process peak RSS ${mb(bytes)}")
    s"Memory: heap peak ${mb(peak)}, max after GC ${mb(maxAfterGc.get)}, " +
      s"limit ${mb(Runtime.getRuntime.maxMemory)} (committed ${mb(heap.getCommitted)}); " +
      f"GC: $gcCount collections, ${gcMillis / 1000.0}%.1f s$rss"
  }

  /** Print [[summary]] to stderr and the log. */
  def report(): Unit = {
    val s = summary()
    Console.err.println(s)
    logger.info(s)
  }

  private def mb(bytes: Long): String = f"${bytes / 1048576.0}%.0f MB"

  /** Peak resident set size from `/proc/self/status` (Linux only). */
  private def peakRss: Option[Long] =
    Try(Files.readAllLines(Paths.get("/proc/self/status")).asScala.collectFirst {
      case line if line.startsWith("VmHWM:") => line.trim.split("\\s+")(1).toLong * 1024
    }).toOption.flatten
}
