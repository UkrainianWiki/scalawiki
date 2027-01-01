package org.scalawiki.transport

import org.scalawiki.util.AsyncGate
import sttp.capabilities.Effect
import sttp.client4.wrappers.DelegateBackend
import sttp.client4.{Backend, GenericRequest, Response}

import java.util.concurrent.ConcurrentHashMap
import scala.concurrent.{ExecutionContext, Future}

/** A backend that has at most [[WikiConfigs.MaxConcurrent]] requests in flight at each host: the
  * API of a wiki, its `index.php` and plain pages together, from every bot that shares the backend.
  */
private[scalawiki] final class HostLimit private (delegate: Backend[Future])(implicit
    ec: ExecutionContext
) extends DelegateBackend[Future, Any](delegate)
    with Backend[Future] {

  private val gates = new ConcurrentHashMap[String, AsyncGate]()

  override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
    gates
      .computeIfAbsent(
        request.uri.authority.fold("")(_.toString),
        _ => new AsyncGate(WikiConfigs.MaxConcurrent)
      )
      .submit(delegate.send(request))
}

private[scalawiki] object HostLimit {

  /** The backend itself when it is limited already. */
  def apply(backend: Backend[Future])(implicit ec: ExecutionContext): Backend[Future] =
    backend match {
      case limited: HostLimit => limited
      case _                  => new HostLimit(backend)
    }
}
