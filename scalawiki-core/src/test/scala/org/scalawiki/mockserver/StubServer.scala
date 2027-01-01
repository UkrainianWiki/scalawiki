package org.scalawiki.mockserver

import scala.compiletime.uninitialized
import org.mockserver.integration.ClientAndServer.startClientAndServer
import org.specs2.specification.BeforeAfterEach
import org.specs2.specification.core.Fragments
import org.specs2.specification.create.FragmentsFactory

trait StubServer extends BeforeAfterEach with FragmentsFactory {
  val Host = "localhost"
  val Protocol = "http"

  import org.mockserver.integration.ClientAndServer

  var mockServer: ClientAndServer = uninitialized

  /** The free port that the server of this example has taken. */
  def Port: Int = mockServer.getLocalPort

  override def before: Fragments = Fragments(fragmentFactory.step {
    mockServer = startClientAndServer(0)
  })

  override def after: Fragments = Fragments(fragmentFactory.step {
    mockServer.stop()
  })

  def url(path: String) = s"$Protocol://$Host:$Port$path"
}
