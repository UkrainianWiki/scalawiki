package org.scalawiki.container

import org.specs2.mutable.Specification

/** Needs no Docker: the switch decides with which hosts the build starts this JVM. */
class NoOtherHostsSpec extends Specification {

  "the container specs" should {
    "start only in a JVM that cannot find the real wikis" in {
      def check = WikiContainer.requireNoOtherHosts()
      if (WikiContainer.isEnabled) check must not(throwA[Throwable])
      else check must throwA[RuntimeException]("cannot find the real wikis")
    }
  }
}
