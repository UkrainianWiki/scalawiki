package org.scalawiki.mockserver

import scala.compiletime.uninitialized
import org.mockserver.integration.ClientAndServer.startClientAndServer
import org.specs2.specification.BeforeAfterEach
import org.specs2.specification.core.Fragments
import org.specs2.specification.create.FragmentsFactory

trait StubServer extends BeforeAfterEach with FragmentsFactory {
  val Port = 8080
  val Host = "localhost"
  val Protocol = "http"

  import org.mockserver.integration.ClientAndServer

  var mockServer: ClientAndServer = uninitialized

  override def before: Fragments = Fragments(fragmentFactory.step {
    mockServer = startClientAndServer(Port)
  })

  override def after: Fragments = Fragments(fragmentFactory.step {
    mockServer.stop()
  })

  def url(path: String) = s"$Protocol://$Host:$Port$path"
}
