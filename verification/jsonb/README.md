# JSON-B provider verification

Guiced representations use Jackson 3 by default. The released `json-representation` artifact does not ship a
Jakarta JSON-B provider, and the `rest` build bans Yasson and Parsson as dependencies with an enforcer rule. An application that
wants JSON-B declares the provider itself:

```xml
<dependency>
  <groupId>jakarta.json.bind</groupId>
  <artifactId>jakarta.json.bind-api</artifactId>
  <version>3.0.4</version>
</dependency>
<dependency>
  <groupId>org.eclipse.yasson</groupId>
  <artifactId>yasson</artifactId>
  <version>3.0.7</version>
  <scope>runtime</scope>
</dependency>
```

Yasson 3.0.7 brings Eclipse Parsson 1.1.9 as the JSON-P provider and the Jakarta JSON-P API. The pair is
the one used for the official JSON-B 3.0.4 TCK runs in
[MicroProfile-TCK](https://github.com/GuicedEE/MicroProfile-TCK). On JPMS, the application declares
`requires jakarta.json.bind`, `uses jakarta.json.bind.spi.JsonbProvider` and opens its entity packages to the
provider. See the `rest` README for registering a `ContextResolver<Jsonb>`.

Provider ownership:

| Concern | Owner |
| --- | --- |
| JSON-B API and provider selection | the application, through its dependencies |
| Default Guiced JSON codec | `json-representation` (Jackson 3) |
| Provider version used for acceptance | Eclipse Yasson 3.0.7, read from the module descriptor or the jar manifest |

A deployment without a provider fails with `jakarta.json.bind.JsonbException: JSON Binding provider
org.eclipse.yasson.JsonBindingProvider not found` from `JsonbBuilder.create()` and `JsonbProvider.provider()`.
A deployment that declares only the JSON-B API must also declare the JSON-P API, because the JSON-B API
module requires `jakarta.json`.

## Clean deployment check

```
python verification/jsonb/verify.py --work <scratch directory outside the repository> [--offline]
```

Options select the released `json-representation` version (`--guiced`, default 2.8.0), the API versions and the
provider versions. The script resolves two clean runtimes with Maven, `with-provider` and `without-provider`,
compiles `src` and runs it four times (module path and class path for each runtime):

* with a provider: exactly one `org.eclipse.yasson.JsonBindingProvider` at the pinned version is discovered by
  `ServiceLoader` and `JsonbProvider.provider()`, `JsonbBuilder.create()` returns a Yasson `Jsonb`, and
  binding of properties, `@JsonbProperty`, `@JsonbTransient`, records, generic types, a naming strategy, an
  adapter and malformed or mismatched input (JsonbException) is checked.
* without a provider: the resolved runtime carries no Yasson or Parsson jar, no provider is visible and
  JSON-B fails with a JsonbException.

The script writes `result.json` with the outputs and the SHA-256 of the provider and API jars.

## Official TCK

The official `jakarta.json.bind:jakarta.json.bind-tck:3.0.4` suite runs from the `jsonb` module of
MicroProfile-TCK. On a machine whose default locale is not US English, set the locale, and give the signature
test its API jars and a JDK image directory:

```
mvn -o -B -ntp -f jsonb/pom.xml test "-Dtck.reports.directory=<reports>" \
  "-Dtck.jvm.args=-Duser.language=en -Duser.country=US -Djimage.dir=<image> \"-Dsignature.sigTestClasspath=<jsonb api jar>;<jsonp api jar>;<image>/java.base;<image>/java.rmi;<image>/java.sql;<image>/java.naming\""
```

The suite has two CDI SE classes (`AdaptersCustomizationCDITest`, `SerializersCustomizationCDITest`) that start
a CDI SE container. The Guiced CDI Lite runtime does not provide one, so they error and are recorded as
unmet, never as passes. Six methods are `@Disabled` upstream.
