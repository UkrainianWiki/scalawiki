package org.scalawiki.wlx.stat

import org.specs2.mutable.Specification

import scala.concurrent.duration._

class MemoryStatsSpec extends Specification {

  "MemoryStats" should {

    "count the heap on both sides of a collection" in {
      MemoryStats.sample("G1 Young Generation", "end of minor GC", 900L, 500L) ===
        MemoryStats.Sample(used = 900L, afterGc = 500L)
      MemoryStats.sample("G1 Old Generation", "end of major GC", 900L, 100L) ===
        MemoryStats.Sample(used = 900L, afterGc = 100L)
      MemoryStats.sample("ZGC Cycles", "end of GC cycle", 900L, 300L) ===
        MemoryStats.Sample(used = 900L, afterGc = 300L)
    }

    "leave G1's concurrent-cycle pauses out of the heap after GC" in {
      // JDK 20+ reports remark and cleanup, which leave the young generation full
      MemoryStats.sample("G1 Concurrent GC", "end of concurrent GC pause", 860L, 845L) ===
        MemoryStats.Sample(used = 860L, afterGc = 0L)
    }

    "sum up heap and GC activity after a collection" in {
      MemoryStats.install()
      val garbage = (1 to 200).map(_ => new Array[Byte](1 << 16))
      garbage.size === 200
      System.gc()

      // GC notifications arrive asynchronously
      eventually(retries = 50, sleep = 100.millis) {
        MemoryStats.summary() must beMatching(
          """Memory: heap peak [1-9]\d* MB, max after GC \d+ MB, limit \d+ MB \(committed \d+ MB\); GC: [1-9]\d* collections, \d+\.\d s.*"""
        )
      }
    }
  }
}
