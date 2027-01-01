# scalawiki
<img src="https://github.com/UkrainianWiki/scalawiki/blob/master/resources/scalawiki.png?raw=true"  align="right" width="100" />
scalawiki is an experimental MediaWiki client in Scala on early stages of development.



[![CI](https://github.com/UkrainianWiki/scalawiki/actions/workflows/ci.yml/badge.svg)](https://github.com/UkrainianWiki/scalawiki/actions/workflows/ci.yml)

**Requirements:** Java 21 or later, to build and to use the jars, which are compiled for Java 21. Scala 3, sbt. See [RUNNING.md](RUNNING.md) to run the WLM/WLE statistics.


Why [another client library for MediaWiki](https://www.mediawiki.org/wiki/API:Client_code)?

I didn't know any Java client that supported [generators](https://www.mediawiki.org/wiki/API:Query#Generators) (fetching properties from articles listed by list query in a single request). JWBF [only recently] (https://github.com/eldur/jwbf/issues/21) got the ability to query more than 1 page at a time. 

When Wikipedia sites are real Big Data it is just a show stopper. Fetching information about Wiki Loves Monuments uploads in such ineffective way will take almost a day even for one country, when could be done in several minutes otherwise in batches.

This library uses [Scala Futures](http://docs.scala-lang.org/overviews/core/futures.html) for easy job parallelization.

# Goals
  * Fully support [MediaWiki API](https://www.mediawiki.org/wiki/API:Main_page)
  * Support different backends - MediaWiki API, [xml dumps](https://meta.wikimedia.org/wiki/Data_dumps), [MediWiki database](https://www.mediawiki.org/wiki/Manual:Database_layout). Support copying data between backends (importing and exporting xml dumps to database, storing data retrived by MediaWiki API to xml dumps or database).
  * Good test coverage

# Releases

| version | Scala | Java | notes |
|---------|-------|------|-------|
| `0.8.x` | 3.9 | 21 | The Scala 3 and Java 21 line. `0.8.0-M1` ([release notes](docs/migration/0.8.0-M1.md), [phase 1 check](docs/migration/perf/phase-1.md)) is the first of it; `0.8.0-M2` ([release notes](docs/migration/0.8.0-M2.md)) is next, over mediawiki4s. |
| `0.7.0` | 2.13 | 17 | The last Scala 2.13 and Java 17 release; fixes to this line go to the branch `0.7.x`. Later releases are Scala 3 (JDK 21), and from `0.8.0-M2` over [mediawiki4s](https://github.com/UkrainianWiki/mediawiki4s). |
| `0.7.0-M1` | 2.13 | 17 | The first release published from a tag: the same code as `0.7.0` without this section. |

# Using a release

Releases are published to GitHub Packages (Maven) from plain version tags (`0.7.0-M1`, `0.7.0`): `scalawiki-core`, `scalawiki-dumps` and `scalawiki-wlx` (and, up to `0.8.0-M1`, `http-extensions`), for Scala 2.13 up to `0.7.x`, for Scala 3 from `0.8.0-M1`. Add the resolver and the dependency:

```scala
resolvers += "GitHub Packages (scalawiki)" at "https://maven.pkg.github.com/UkrainianWiki/scalawiki"
// a Scala 2.13 project: 0.7.0, the last 2.13 release
libraryDependencies += "org.scalawiki" %% "scalawiki-core" % "0.7.0"
```

A Scala 3 project needs `0.8.0-M1` or later (`%%` then picks the `_3` artifacts).

GitHub Packages asks for a token even for public packages, and only a **classic** personal access token works with its Maven registry: create one with the `read:packages` scope only, and keep it in `~/.sbt/1.0/github.sbt` (global settings for every sbt build on the machine, outside any repository):

```scala
credentials += Credentials("GitHub Package Registry", "maven.pkg.github.com",
  "<your GitHub login>", "<classic PAT with read:packages only>")
```

To build against a local change instead, publish it locally as [mediawiki4s](#mediawiki4s) says and depend on `0.8.0-SNAPSHOT`.

# mediawiki4s

`scalawiki-core` depends on [mediawiki4s](https://github.com/UkrainianWiki/mediawiki4s) (`mediawiki4s-core`, and `mediawiki4s-testkit` for its tests), which is not published yet. sbt therefore builds it from source: it clones the repository at one commit into `~/.sbt/1.0/staging` (the first build needs git and takes about a minute more) and compiles it with this build. Its tests do not run here. Until mediawiki4s is published, `scalawiki-core` can be published locally only: the [Publish workflow](.github/workflows/publish.yml) refuses.

**Moving the pin:** put the full hash of a commit of mediawiki4s's `main` with green CI into `Mediawiki4sCommit` in [project/Dependencies.scala](project/Dependencies.scala), never a branch or a tag, then `sbt reload` and `sbt test`.

**Trying a local mediawiki4s:** publish it under a version of its own, in its checkout,

```bash
sbt 'set ThisBuild / version := "0.0.0-LOCAL"' \
  model/publishLocal core/publishLocal testkit/publishLocal
```

(these three are all that scalawiki needs; with `publishLocal` alone sbt builds some thirty
artifacts and runs out of its default memory)

and build scalawiki against that version instead of the pinned commit:

```bash
sbt -Dscalawiki.mediawiki4s=0.0.0-LOCAL test
```

After changing mediawiki4s, publish it under a new version, so that sbt takes the change.

A project that takes scalawiki from `publishLocal` needs the mediawiki4s that scalawiki's POM names, and the pinned build publishes none. So publish mediawiki4s locally as above, and scalawiki against it:

```bash
sbt -Dscalawiki.mediawiki4s=0.0.0-LOCAL 'set ThisBuild / version := "0.8.0-SNAPSHOT"' publishLocal
```

**Login:** `LoginInfo.fromEnv()` reads `SCALAWIKI_LOGIN` and `SCALAWIKI_PASSWORD`; when neither is
set, `MEDIAWIKI4S_BOT_USER` and `MEDIAWIKI4S_BOT_PASSWORD`.

**Log:** mediawiki4s logs to the JDK's `System.Logger`; `scalawiki-core` brings
`slf4j-jdk-platform-logging`, so its warnings and retry notices come to SLF4J, under the name
`ua.org.wikimedia.mediawiki4s`.

**Settings** of the configuration that scalawiki gives mediawiki4s for a wiki, as environment variables: `SCALAWIKI_USER_AGENT` (else `MEDIAWIKI4S_USER_AGENT`, else scalawiki's project page) and `SCALAWIKI_WRITE_INTERVAL`, a pause between writes in whole seconds (none by default).

# Licence

GPL-3.0-or-later from `0.8.0-M2`; see [LICENSE](LICENSE). A program that includes the library and is distributed must be under a GPL-compatible licence; a program that is only run is not affected.

Versions up to `0.8.0-M1`, and the `0.7.x` line, are under the [Apache License 2.0](licenses/Apache-2.0.md). Contributions made under it keep its terms within the whole. So do the files copied from other projects, whose headers name their own licences: `PimpedFuture.scala` (spray, Apache-2.0) and `AlphanumComparator.java` (Apache-2.0 and LGPL-2.1-or-later). `http-extensions`, which those versions have, is under LGPL-3.0, its list of top-level domains under MPL-2.0.
