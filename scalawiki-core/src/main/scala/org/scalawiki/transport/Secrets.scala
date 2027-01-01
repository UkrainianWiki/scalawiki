package org.scalawiki.transport

import java.util.Locale

/** Which parameters of a request may hold a secret, and what is shown in place of their values. */
private[scalawiki] object Secrets {

  val Redacted = "<redacted>"

  /** Whether the parameter's name contains `token` or `password`, or is `retype`, in any case. */
  def isSecret(name: String): Boolean = {
    val lower = name.toLowerCase(Locale.ROOT)
    lower.contains("token") || lower.contains("password") || lower == "retype"
  }

  def redacted(params: Map[String, String]): Map[String, String] =
    params.map { case (name, value) => name -> (if (isSecret(name)) Redacted else value) }
}
