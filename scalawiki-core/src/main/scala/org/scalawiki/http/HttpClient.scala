package org.scalawiki.http

import scala.concurrent.Future

/** Reads addresses that are not the API of a wiki. */
trait HttpClient {

  /** The body as text, whatever the status of the answer. */
  def get(url: String): Future[String]

  /** The body as it is, whatever the status of the answer. */
  def getBytes(url: String): Future[Array[Byte]]
}

object HttpClient {

  def get(): HttpClient = new HttpClientSttp()
}
