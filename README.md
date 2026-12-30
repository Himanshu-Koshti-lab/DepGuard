# DepGuard

DepGuard is short for Dependency Guard. Search for a Java library by name, or paste a project file, and see every jar it brings in on a map,
with the known vulnerabilities of each jar.

**Watch the video** (68 seconds, with sound):

https://github.com/user-attachments/assets/59ece86e-7853-476b-975b-aa883433b101

The start page:

![The DepGuard start page, with a search box, tabs for Maven and Gradle, and common libraries to start with](docs/start.png)

Search by name:

![Typing "spring web" lists matching libraries on the left. The picked one, spring-boot-starter-webmvc, has its map on the right](docs/search.png)

See every jar of a project once, with lines to the jars it needs. Each family of jars has a colour. Click a family in
the key to see only its jars lit. Drag to move the map, pinch or hold Ctrl and scroll to zoom:

![A project's map of 25 jars in space. The project is a sun, its jars are planets in the colours of Spring, Jackson, JUnit and others, with the vulnerabilities of each jar](docs/map-project.png)

| On the map | What it means |
| --- | --- |
| Sun | your project, or the library you searched for |
| Planet | a jar. The bigger it is, the more jars need it |
| Coloured cloud | jars of the same family |
| Red or orange glow | the jar has critical or high vulnerabilities |
| Ring around a planet | the jar was asked for in several versions |
| Black hole | no repository has the library, or its pom has errors |
| Lights on the lines | the ways to the jar you picked or point at |

Click a jar to see only its own map: all the ways it comes in, and what it brings in. Esc brings the other jars back:

![The map of spring-core. Blue lines lead from the project through six Spring jars to it, and a grey one to the jar it brings in](docs/map.png)

The panel on the right shows its XML. For a vulnerable jar, it also shows the change to `pom.xml` that fixes it, with
the exclusion on the library that brings it in:

![The map of commons-lang3, and a panel with its vulnerability, its XML and the fix in green](docs/xml-panel.png)

When a jar is asked for in several versions, only one is used. The map shows which one won and where it comes from, and
crosses out the others with the jars that asked for them. The button below the map leaves only these jars lit:

![A map where slf4j-api 2.0.9 comes from the project, and 2.0.13 from logback-classic and 1.7.36 from httpclient5 and two others are crossed out](docs/map-versions.png)

When no repository has a library, the rest of the map is still there. The library that is missing is marked, because
what it needs can't be shown:

![The map of hive-exec, with a dashed box around pentaho-aggdesigner-algorithm that says "not found"](docs/map-missing.png)

The arrows turn the map from left to right or from top to bottom. A window that is higher than wide starts with top to
bottom:

![The same map in a tall window, from the project at the top down to the jars it needs](docs/map-top-to-bottom.png)

Add your company's repository, with a login if it needs one, and switch Maven Central on or off:

![The Repositories window with Maven Central, Google's Maven repository and the form to add a company Nexus](docs/repositories.png)

Paste a whole `pom.xml`, choose how far versions may move, and get one fixed file back:

![The Patch, Minor and Major choice, the Fix everything button, and the fixed pom.xml with its changes in green](docs/fix-everything.png)

A library you searched for has no file to fix. When it has known vulnerabilities, the same place at the top right takes
you to the tab for your `pom.xml` or Gradle build:

![log4j-core 2.14.1 with its vulnerabilities, and links to paste a pom.xml or a Gradle build at the top right](docs/fix-hint.png)

For a Gradle project, use the third tab. It has the same map, details and Fix everything, and it gives each
changed file back under its own name:

![The Gradle tab with a build.gradle.kts, gradle.properties and libs.versions.toml, and the map of the runtime classpath](docs/gradle.png)

![The fixed build.gradle.kts and gradle.properties, with the changes in green](docs/gradle-fix.png)

See what is wrong with each jar and which version fixes it:

![Each vulnerable jar with its entries, their level, a short description and the version with the fix](docs/vulnerabilities.png)

The screenshots use a small example project. The vulnerabilities in them were looked up on 25 December 2026, so the
numbers will differ today.

## Run it

You need Java 17 or newer, Maven, and an internet connection.

```
cd backend
mvn spring-boot:run
```

Then open http://localhost:8080

From an IDE, open the `backend` folder as a Maven project and run `DepGuardApplication`.

To make one file you can copy to another machine:

```
cd backend
mvn package
java -jar target/depguard.jar
```

## What you can enter

| Input | Example |
| --- | --- |
| A name | `spring web`, `jackson`, `jwt token` |
| A full name, version optional | `org.slf4j:slf4j-api:2.0.17` |
| A Maven project | a whole `pom.xml`, or `<dependency>` blocks from it |
| A Gradle project | `build.gradle` or `build.gradle.kts`, and if you have them `gradle.properties` and `libs.versions.toml` |

## How it works

- **Search** asks Maven Central's search service, then ranks the answers again so that widely used
  libraries come first. The built-in list of those is `backend/src/main/resources/well-known-libraries.txt`.
- **The tree** is worked out by Maven Resolver, the library Maven 3.9 uses itself. It downloads pom
  files only, never the jars, and keeps them in your normal `.m2` folder.
- **Repeats and replaced versions** stay in the plain text, so you can see who asked for which version and which one
  won. The map has every jar once.
- **Repositories that poms name** are asked as well, except those with plain http, as in Maven. Old libraries often
  name one that is gone. Then the search goes on without it, where Maven would stop.
- **Vulnerabilities** come from [OSV.dev](https://osv.dev), a free public database that needs no account.
  The map appears first and the check fills in after it.
- **The fix** for a jar you asked for directly is a new version. For a jar that another library brings in,
  it is an `<exclusion>` on every direct dependency that leads to it, plus the fixed version as a
  dependency of your own. Without a fixed version, only the exclusion is shown.
- **Fix everything** changes a whole `pom.xml`. It raises versions where your file sets them: the parent, an
  imported bom, a property or the version itself. Only when a jar is nowhere in the file does it add an entry to
  `dependencyManagement`. After each step it works out the tree and checks it again, and the rest of your file,
  comments and spacing included, stays as it was.

| Largest update allowed | What may change | Example |
| --- | --- | --- |
| Patch | only the last part of a version | 2.14.1 to 2.14.2 |
| Minor (the default) | anything but the first number | 2.14.1 to 2.17.1 |
| Major | any version, so your code may need changes | 5.3 to 6.1 |

The limit covers every jar in the tree. If a fix would push some other jar further than you allow, it is left out,
and the page says why.

Good to know:

- Run your own tests after a fix. The app checks versions and vulnerabilities, not whether your code still works.
- Fix everything looks at the dependencies of the project you paste. It leaves build plugins and Maven profiles alone.

- "None known" means that OSV.dev lists nothing for that version today. It is not a promise that the jar is safe.
- The version suggested as a fix clears everything listed for that jar. Check the result again after
  updating, because a newer version can have problems of its own.
- Jars that are released together, such as `log4j-core` and `log4j-api`, usually have to stay on one
  version. The panel names them. If your project gets its versions from a parent such as Spring Boot's,
  check the tree again after the change.
- If OSV.dev can't be reached, the page says that the jars were not checked. It never shows them as clean.
- The check sends the name and version of every jar in the tree to OSV.dev, including your company's own libraries.

- When versions clash, the build tool's own rule applies. In Maven the version closest to your project wins,
  in Gradle the newest one does.
- A Spring Boot starter on its own is shown with Spring Boot's version list applied, as in a project
  that uses the Spring Boot parent.
- In a project with several modules, paste the `pom.xml` of the module you care about. Its parent has
  to be in a repository the app can reach.
- Name search covers Maven Central only. For a library in your own repository, enter its full name, such as
  `com.company:billing`. Full names are looked up in every repository that is switched on.

## Gradle projects

Gradle works out a separate set of jars for running, compiling, testing and annotation processors. Pick one with
**Classpath** above the map. The vulnerability check and Fix everything always cover all of them.

The app follows Gradle's rules: the newest version wins, unless a platform, `strictly`, `force` or an exclusion says
otherwise. It also reads the extra metadata that many libraries publish for Gradle. With Spring's
dependency-management plugin, that plugin's rules apply.

Fix everything changes a version where your files set it: the Spring Boot plugin, a platform, a variable,
`gradle.properties`, the version catalog or the dependency itself. For a jar that is nowhere in your files it adds a
`constraints` entry, or one in `dependencyManagement` if you use Spring's plugin.

What it can't see:

- The build file is read, not run. Versions worked out by code, `if` blocks, `eachDependency` rules and
  plugins of your own are not taken into account. A dependency whose version can't be found is skipped, and the page says so.
- Only the files you paste count. Dependencies on other projects of the same build are left out.
- Version ranges and libraries that need each other in a circle can now and then end up on another version
  than in Gradle. To compare, run `gradle dependencies`.

## Settings

Everything is in `backend/src/main/resources/application.properties`: port, repositories, search
address, vulnerability address and cache folder.

**Your own repositories** are added on the page, with **Repositories** at the top left. Any Maven repository
works, such as Nexus or Artifactory. Use the address of the repository itself, which usually contains
`/repository/` or `/artifactory/`.

- They are searched from top to bottom. One that doesn't answer is skipped, and the page says so.
- If your company's repository already includes Maven Central, switch Maven Central off. Then nothing is looked up there.
  Name search and the vulnerability check still use the internet.
- The list is saved in `.depguard/repositories.json` in your home folder. Only your user account can read the file,
  but the password in it is not encrypted, so use a token with read access if your company offers one.
- A login is sent only to the repository it belongs to.
- Up to version 1.1 this app was called Jar Tree. The list it saved in `.jar-tree` moves to `.depguard` at the first start.

**If Java doesn't trust your company's certificate**, use the certificates of your computer. On Windows:

```
mvn spring-boot:run -Dspring-boot.run.jvmArguments="-Djavax.net.ssl.trustStoreType=Windows-ROOT"
```

On other systems, point `-Djavax.net.ssl.trustStore` to a Java trust store that holds the company certificate.

**Behind a proxy**, pass Java's standard settings:

```
mvn spring-boot:run -Dspring-boot.run.jvmArguments="-Dhttps.proxyHost=proxy.example.com -Dhttps.proxyPort=8080"
```

## Change the page

The page is React with Vite, in `frontend`. A finished build is already inside the backend, so you
only need Node (22.12 or newer) if you want to change it.

```
cd frontend
npm install
npm run dev      # http://localhost:5173, with the Java app running as well
npm run build    # puts the finished page into the backend
npm test         # checks the XML, the Gradle lines and the comparison the page shows
```

## Folders

```
backend/src/main/java/com/depguard
  DepGuardApplication.java     starts the app
  web/                        the addresses the page calls
  resolve/                    reads the input and works out the tree
  search/                     finds libraries by name
  security/                   looks up known vulnerabilities
  fix/                        raises versions until they go away, and changes a pom.xml
  gradle/                     reads Gradle files, works out their trees and changes them
  repository/                 keeps the list of repositories and checks that they answer
backend/src/test              tests, no internet needed
frontend/src                  the React page
```

| Address | What it does |
| --- | --- |
| `GET /api/search?q=spring web` | finds libraries by name |
| `GET /api/versions?group=org.slf4j&artifact=slf4j-api` | lists versions, newest first |
| `POST /api/tree` with `{"input": "org.slf4j:slf4j-api:2.0.17"}` | returns the tree |
| `POST /api/vulnerabilities` with `{"jars": [{"groupId": "org.slf4j", "artifactId": "slf4j-api", "version": "2.0.17"}]}` | returns the jars with known vulnerabilities |
| `POST /api/fix` with `{"input": "<project>…</project>", "limit": "minor"}` | returns the fixed pom.xml, its changes and what is left |
| `POST /api/gradle/tree` with `{"build": "…", "properties": "…", "catalog": "…"}` | returns the tree of each classpath |
| `POST /api/gradle/fix` with the same and `"limit": "minor"` | returns the fixed files, their changes and what is left |
| `GET /api/repositories` and `PUT /api/repositories` | read and replace the list of repositories |
| `POST /api/repositories/test` | checks that one repository answers |
