import sbt.Keys._
import Dependencies._

ThisBuild / Test / fork := true

// Tests use the wikis anonymously: LoginInfo.fromEnv ignores SCALAWIKI_LOGIN / SCALAWIKI_PASSWORD
// in the forked test JVM unless sbt runs with -Dscalawiki.allowTestLogin=true (no CI job does).
// Specs that read live wikis at volume run only with -Dscalawiki.live=true.
ThisBuild / Test / javaOptions ++= {
  val anonymous = !sys.props.get("scalawiki.allowTestLogin").contains("true")
  Seq(s"-Dscalawiki.anonymous=$anonymous") ++ sys.props.get("scalawiki.live").map(v => s"-Dscalawiki.live=$v")
}

// The container specs (bots and writes against a MediaWiki in Docker) run only with
// -Dscalawiki.container=true. The test JVM then knows no host but localhost, so that nothing it
// runs, a bot with a wiki's address built in least of all, can reach a real wiki.
ThisBuild / Test / javaOptions ++= {
  val hosts =
    (ThisBuild / baseDirectory).value / "scalawiki-core/src/test/resources/container/hosts"
  if (sys.props.get("scalawiki.container").contains("true"))
    Seq("-Dscalawiki.container=true", s"-Djdk.net.hosts.file=$hosts")
  else Nil
}

// UTF-8 stdout/stderr so Cyrillic in reports/tests isn't mangled to '?'.
ThisBuild / Test / javaOptions ++= Seq(
  "-Dfile.encoding=UTF-8",
  "-Dsun.stdout.encoding=UTF-8",
  "-Dsun.stderr.encoding=UTF-8"
)

// Versions come from git tags (sbt-dynver): a commit tagged 0.7.0 builds as 0.7.0; any other
// commit, or a dirty tree, as a -SNAPSHOT (e.g. 0.7.0-3-1a2b3c4d-SNAPSHOT). Tags are plain
// numbers, like the existing 0.6.x ones. Local development with wlxjury overrides it:
//   sbt 'set ThisBuild / version := "0.8.0-SNAPSHOT"' publishLocal
ThisBuild / dynverVTagPrefix := false
ThisBuild / dynverSeparator := "-"
ThisBuild / dynverSonatypeSnapshots := true
ThisBuild / versionScheme := Some("early-semver")

// Releases go to GitHub Packages (Maven), from .github/workflows/publish.yml on a tag push.
// The workflow's GITHUB_TOKEN (packages: write) publishes; a person needs a classic PAT with
// write:packages in GITHUB_TOKEN to publish by hand. Without a token, publishLocal still works.
ThisBuild / publishMavenStyle := true
ThisBuild / publishTo := Some("GitHub Packages" at "https://maven.pkg.github.com/UkrainianWiki/scalawiki")
ThisBuild / credentials ++= sys.env.get("GITHUB_TOKEN").toSeq.map { token =>
  Credentials("GitHub Package Registry", "maven.pkg.github.com", sys.env.getOrElse("GITHUB_ACTOR", "token"), token)
}
// The POMs must not send consumers to this build's resolvers
ThisBuild / pomIncludeRepository := { _ => false }
ThisBuild / homepage := Some(url("https://github.com/UkrainianWiki/scalawiki"))
ThisBuild / scmInfo := Some(
  ScmInfo(url("https://github.com/UkrainianWiki/scalawiki"), "scm:git:https://github.com/UkrainianWiki/scalawiki.git")
)

lazy val commonSettings = Seq(
  organization := "org.scalawiki",
  scalaVersion := Scala3V,
  // Java 21 baseline: bytecode (class file 65) and JDK API both limited to 21.
  scalacOptions := Seq("-release:21", "-feature"),
  javacOptions ++= Seq("--release", "21"),
//  conflictManager := ConflictManager.strict,
  licenses := Seq(License.GPL3_or_later),
  Keys.resolvers ++= Dependencies.resolvers,
  libraryDependencies ++= Seq(
    Library.Specs2.core % Test,
    Library.Specs2.matcherExtra % Test,
    "com.google.jimfs" % "jimfs" % JimFsV % Test,
    "org.mockito" %% "mockito-scala" % MockitoScalaV % Test,
    "org.mock-server" % "mockserver-netty" % MockServerV % Test
  ),
  dependencyOverrides ++= Dependencies.overrides,
  // Mockito's agent, given to the forked test JVM at start: attaching it at run time is deprecated.
  // The JVM reads what follows the first `=` of -javaagent as the agent's options, so a jar whose
  // path holds one is left to Mockito's own attach (a warning on JDK 21) rather than break the JVM.
  Test / javaOptions ++= (Test / dependencyClasspath).value
    .filter(_.get(moduleID.key).exists(m => m.organization == "org.mockito" && m.name == "mockito-core"))
    .map(_.data.getAbsolutePath)
    .filterNot(_.contains('='))
    .map(path => s"-javaagent:$path"),
  initialize := {
    val _ = initialize.value
    val required = VersionNumber("21")
    val curr = VersionNumber(sys.props("java.specification.version"))
    assert(
      CompatibleJavaVersion(curr, required),
      s"Java $required or above required, found $curr (${sys.props("java.home")}); set JAVA_HOME to a JDK 21+"
    )
  },
  assembly / assemblyJarName := {
    s"${name.value}-${version.value}.jar"
  },
  assembly / test := {},
  assembly / assemblyMergeStrategy := {
    case PathList("org", "xmlpull", "v1", xs @ _*) => MergeStrategy.first
    // JPMS module descriptors from multiple deps collide and are irrelevant on the classpath
    case "module-info.class"                       => MergeStrategy.discard
    case x if x.endsWith("/module-info.class")     => MergeStrategy.discard
    case PathList("META-INF", "versions", _, "module-info.class") =>
      MergeStrategy.discard
    case x =>
      val oldStrategy = (assembly / assemblyMergeStrategy).value
      oldStrategy(x)
  }
)

// Published: http-extensions, scalawiki-core, scalawiki-dumps, scalawiki-wlx (libraries).
// Not published: this aggregate and scalawiki-bots (an application; assembly jars instead).
lazy val scalawiki = (project in file("."))
  .settings(commonSettings)
  .settings(publish / skip := true)
  .dependsOn(core, bots, dumps, wlx, `http-extensions`)
  .aggregate(core, bots, dumps, wlx, `http-extensions`)

// mediawiki4s is not published yet: sbt clones it at the pinned commit and builds it with this
// build (an sbt source dependency). -Dscalawiki.mediawiki4s={version} takes that published version
// instead, e.g. one from publishLocal in a local mediawiki4s (README, "mediawiki4s").
def mediawiki4sProject(id: String) =
  ProjectRef(uri(s"https://github.com/UkrainianWiki/mediawiki4s.git#$Mediawiki4sCommit"), id)
lazy val mediawiki4sCore = mediawiki4sProject("core")
lazy val mediawiki4sTestkit = mediawiki4sProject("testkit")

def withMediawiki4s(project: Project): Project =
  sys.props.get("scalawiki.mediawiki4s") match {
    case None => project.dependsOn(mediawiki4sCore, mediawiki4sTestkit % Test)
    case Some(version) =>
      project.settings(
        libraryDependencies ++= Seq(
          "ua.org.wikimedia" %% "mediawiki4s-core" % version,
          "ua.org.wikimedia" %% "mediawiki4s-testkit" % version % Test
        )
      )
  }

lazy val core = withMediawiki4s(Project("scalawiki-core", file("scalawiki-core")))
  .settings(commonSettings: _*)
  .settings(libraryDependencies ++= {
    Seq(
      Library.Pekko.actor,
      Library.Pekko.slf4j,
      Library.Pekko.stream,
      Library.Pekko.http,
      Library.Pekko.httpCaching,
      Library.Play.json,
      "com.typesafe" % "config" % TypesafeConfigV,
      "ch.qos.logback" % "logback-classic" % LogbackClassicV,
      "org.sweble.wikitext" % "swc-engine" % SwcEngineV exclude (
        "org.jsoup",
        "jsoup"
      ),
      "javax.xml.bind" % "jaxb-api" % "2.3.1",
      "de.fau.cs.osr.ptk" % "ptk-common" % "3.0.8",
      Library.Commons.codec,
      "org.jsoup" % "jsoup" % JSoupV,
      "com.softwaremill.retry" %% "retry" % RetryV,
      "org.testcontainers" % "testcontainers" % TestcontainersV % Test
    )
  })
  .dependsOn(`http-extensions`)

lazy val bots = Project("scalawiki-bots", file("scalawiki-bots"))
  .dependsOn(core % "compile->compile;test->test", wlx)
  .settings(commonSettings: _*)
  .settings(publish / skip := true)
  .settings(
    libraryDependencies ++= Seq(
      "com.github.pathikrit" %% "better-files" % BetterFilesV,
      "org.rogach" %% "scallop" % ScallopV,
      "org.xwiki.commons" % "xwiki-commons-blame-api" % BlameApiV,
      Library.Commons.io,
      Library.Poi.scratchpad,
      Library.Poi.ooxml,
      Library.Poi.ooxmlFull,
      Library.Poi.poi,
      Library.Poi.converter,
      Library.Play.twirlApi,
      "com.github.tototoshi" %% "scala-csv" % ScalaCsvV
    )
  )
  .enablePlugins(SbtTwirl)

lazy val dumps = Project("scalawiki-dumps", file("scalawiki-dumps"))
  .dependsOn(core % "compile->compile;test->test")
  .settings(commonSettings: _*)
  .settings(
    libraryDependencies ++=
      Seq(
        "com.fasterxml" % "aalto-xml" % AaltoXmlV,
        Library.Commons.compress,
        "org.glassfish.jaxb" % "txw2" % "3.0.2" // scala-steward:off
      )
  )

lazy val wlx = Project("scalawiki-wlx", file("scalawiki-wlx"))
  .dependsOn(core % "compile->compile;test->test")
  .settings(commonSettings: _*)
  .settings(
    libraryDependencies ++= Seq(
      "org.jfree" % "jfreechart" % JFreeChartV,
      "com.github.tototoshi" %% "scala-csv" % ScalaCsvV,
      "me.tongfei" % "progressbar" % ProgressBarV,
      "org.rogach" %% "scallop" % ScallopV
    ),
    assembly / mainClass := Some("org.scalawiki.wlx.stat.Statistics")
  )

lazy val `http-extensions` = (project in file("http-extensions"))
  .settings(commonSettings: _*)
  .settings(
    // Copied code under its own licence, http-extensions/LICENSE.
    licenses := Seq("LGPL-3.0" -> url("https://www.gnu.org/licenses/lgpl-3.0.txt")),
    libraryDependencies ++= Seq(
      Library.Pekko.actor,
      Library.Pekko.stream,
      Library.Pekko.http,
      "org.scalacheck" %% "scalacheck" % ScalaCheckV % Test
    )
  )
