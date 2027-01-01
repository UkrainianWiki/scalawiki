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
| `0.8.x` | 3.9 | 21 | The Scala 3 and Java 21 line. Its first tag is `0.8.0-M1`: see its [release notes](docs/migration/0.8.0-M1.md) and the [phase 1 check](docs/migration/perf/phase-1.md). |
| `0.7.0` | 2.13 | 17 | The last Scala 2.13 and Java 17 release; fixes to this line go to the branch `0.7.x`. Later releases are Scala 3 (JDK 21) and move scalawiki onto [mediawiki4s](https://github.com/UkrainianWiki/mediawiki4s). |
| `0.7.0-M1` | 2.13 | 17 | The first release published from a tag: the same code as `0.7.0` without this section. |

# Using a release

Releases are published to GitHub Packages (Maven) from plain version tags (`0.7.0-M1`, `0.7.0`): `http-extensions`, `scalawiki-core`, `scalawiki-dumps` and `scalawiki-wlx`: for Scala 2.13 up to `0.7.x`, for Scala 3 from `0.8.0-M1`. Add the resolver and the dependency:

```scala
resolvers += "GitHub Packages (scalawiki)" at "https://maven.pkg.github.com/UkrainianWiki/scalawiki"
// a Scala 2.13 project: 0.7.0, the last 2.13 release
libraryDependencies += "org.scalawiki" %% "scalawiki-core" % "0.7.0"
```

A Scala 3 project needs `0.8.0-M1` or later (`%%` then picks the `_3` artifacts). Until the first one is published, build against `0.8.0-SNAPSHOT` from a local `publishLocal`, as the last paragraph of this section says.

GitHub Packages asks for a token even for public packages, and only a **classic** personal access token works with its Maven registry: create one with the `read:packages` scope only, and keep it in `~/.sbt/1.0/github.sbt` (global settings for every sbt build on the machine, outside any repository):

```scala
credentials += Credentials("GitHub Package Registry", "maven.pkg.github.com",
  "<your GitHub login>", "<classic PAT with read:packages only>")
```

To build against a local change instead, run `sbt 'set ThisBuild / version := "0.8.0-SNAPSHOT"' publishLocal` here and depend on `0.8.0-SNAPSHOT`.

# Licence

GPL-3.0-or-later from `0.8.0-M2`; see [LICENSE](LICENSE). A program that includes the library and is distributed must be under a GPL-compatible licence; a program that is only run is not affected.

Versions up to `0.8.0-M1`, and the `0.7.x` line, are under the [Apache License 2.0](licenses/Apache-2.0.md). Contributions made under it keep its terms within the whole. So do the files copied from other projects, whose headers name their own licences: `PimpedFuture.scala` (spray, Apache-2.0) and `AlphanumComparator.java` (Apache-2.0 and LGPL-2.1-or-later). `http-extensions` is under [LGPL-3.0](http-extensions/LICENSE), its list of top-level domains under MPL-2.0.
