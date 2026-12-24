package org.scalawiki.dto.history

import java.time.ZonedDateTime

import org.scalawiki.dto.Revision
import org.scalawiki.dto.filter.RevisionFilterDateAndUser
import org.specs2.mutable.Specification

class RevisionFilterSpec extends Specification {

  "revision filter by date" should {

    val now: ZonedDateTime = ZonedDateTime.now

    "filter from" in {
      val r1 = Revision(1, 1).withTimeStamp(now.minusMonths(2))
      val r2 = Revision(2, 1).withTimeStamp(now)

      val rf = new RevisionFilterDateAndUser(from = Some(now.minusMonths(1)))

      val filtered = rf(Seq(r1, r2))

      filtered.size === 1
      filtered.head.revId === Some(2)
    }

    "filter to" in {
      val r1 = Revision(1, 1).withTimeStamp(now.minusMonths(2))
      val r2 = Revision(2, 1).withTimeStamp(now)

      val rf = new RevisionFilterDateAndUser(to = Some(now.minusMonths(1)))

      val filtered = rf(Seq(r1, r2))

      filtered.size === 1
      filtered.head.revId === Some(1)
    }

    "filter from and to" in {
      val r1 = Revision(1, 1).withTimeStamp(now.minusMonths(3))
      val r2 = Revision(2, 1).withTimeStamp(now.minusMonths(2))
      val r3 = Revision(3, 1).withTimeStamp(now.minusMonths(1))
      val r4 = Revision(4, 1).withTimeStamp(now)

      val rf = new RevisionFilterDateAndUser(
        from = Some(now.minusMonths(2)),
        to = Some(now.minusMonths(1))
      )

      val filtered = rf(Seq(r1, r2, r3, r4))

      filtered.size === 2
      filtered.map(_.revId) === Seq(2, 3).map(Option.apply)
    }
  }

}
