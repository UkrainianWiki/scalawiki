package org.scalawiki

trait LoginInfo {
  def login: String

  def password: String
}

case class LoginInfoValue(login: String, password: String) extends LoginInfo

object LoginInfo {

  /** Set to `true` (the build sets it for tests) to make [[fromEnv]] ignore the
    * environment: no bot logs in with its credentials then. A test that must log in
    * needs `-Dscalawiki.allowTestLogin=true` on sbt's command line, which no CI job sets.
    */
  val AnonymousProperty = "scalawiki.anonymous"

  private val Mediawiki4sUser = "MEDIAWIKI4S_BOT_USER"
  private val Mediawiki4sPassword = "MEDIAWIKI4S_BOT_PASSWORD"

  /** The login in the two named variables of the environment; when neither is set, the one in
    * mediawiki4s's, `MEDIAWIKI4S_BOT_USER` and `MEDIAWIKI4S_BOT_PASSWORD`. An empty variable counts
    * as unset.
    */
  def fromEnv(
      loginProp: String = "SCALAWIKI_LOGIN",
      passwordProp: String = "SCALAWIKI_PASSWORD"
  ): Option[LoginInfo] =
    from(sys.env, sys.props.get(AnonymousProperty).contains("true"), loginProp, passwordProp)

  private[scalawiki] def from(
      env: Map[String, String],
      anonymous: Boolean,
      loginProp: String = "SCALAWIKI_LOGIN",
      passwordProp: String = "SCALAWIKI_PASSWORD"
  ): Option[LoginInfo] = {
    def variable(name: String): Option[String] = env.get(name).filter(_.nonEmpty)
    def info(login: Option[String], password: Option[String]): Option[LoginInfo] =
      login.zip(password).map(LoginInfoValue.apply)

    (variable(loginProp), variable(passwordProp)) match {
      case _ if anonymous => None
      case (None, None)   => info(variable(Mediawiki4sUser), variable(Mediawiki4sPassword))
      case (login, password) => info(login, password)
    }
  }

}
