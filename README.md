# Red5 open-source media server

===========

[![Maven Central](https://img.shields.io/maven-central/v/org.red5/red5-server.svg)](http://search.maven.org/#search%7Cga%7C1%7Cg%3A%22org.red5%22)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg?style=flat-square)](http://makeapullrequest.com)


Red5 open-source media server is one of the [free live streaming solutions](https://www.red5.net/open-source-live-streaming/) provided by Red5. Written in Java, it features a flexible plugin architecture for building and experimenting with live streaming and video-on-demand (VOD) applications. Learn more about its key features and capabilities [here](https://www.red5.net/red5-media-server/).

Red5 open-source media server supports the RTMP protocol only. It is ideal for developers, hobbyists, and students who want to experiment with open-source live streaming technology, build a media server, and learn how it works.

For production use cases requiring additional protocols and capabilities, Red5 offers licensed commercial live streaming software: [Red5 Pro](https://www.red5.net/red5-pro/low-latency-streaming-software/) and [Red5 Cloud](https://www.red5.net/red5-cloud-low-latency-live-streaming-platform/). They support ingest via WHIP, Zixi, RTSP, RTMP, SRT, Enhanced RTMP, MPEG-TS, and MOQ (Media over QUIC), with delivery via HLS, LL-HLS, DASH, LL-DASH, SRT, RTSP, RTMP, and MOQ.

Installed more than 1,000,000 times worldwide, Red5 open-source media server has powered applications for organizations including Amazon, the U.S. Department of Defense, Akamai, Harvard University, and many others. The open-source media server also serves as the server core for Red5 Pro and Red5 Cloud.
 
Automatic builds (Courtesy of Apache [OpenMeetings](http://openmeetings.apache.org/)):

 * [Red5](https://ci-builds.apache.org/job/OpenMeetings/job/Red5-server/)
 * [Windows Installer](https://ci-builds.apache.org/job/OpenMeetings/job/red5-installer/)

## Developer Community Support

If you have questions regarding the development, there are a couple of places you get help help from fellow developers:[Join Red5 Slack community](https://red5pro.slack.com/)
Ask your question on [Red5 official subreddit](https://www.reddit.com/r/red5/) or [Stack](https://stackoverflow.com/questions/tagged/red5?sort=newest)

## Maven

Releases are available at [Sonatype - Releases](https://mvnrepository.com/search?q=red5)

Snapshots are available at [Sonatype - Snapshots](https://mvnrepository.com/search?q=red5)

Include the red5-parent in your __pom.xml__  in the __dependencyManagement__ section

```xml
<dependencyManagement>
    <dependencies>
      <dependency>
          <groupId>org.red5</groupId>
          <artifactId>red5-parent</artifactId>
          <version>${red5.version}</version>
          <type>pom</type>
      </dependency>
    </dependencies>
</dependencyManagement>  
```

in addition to any other Red5 projects in the __dependencies__ section

```xml
  <dependency>
      <groupId>org.red5</groupId>
      <artifactId>red5-server</artifactId>
      <version>${red5.version}</version>
      <type>jar</type>
  </dependency>
```

## Build from Source

As of release 2.2.0 the target JDK is JDK 25 (Maven 3.6+). If your Maven rc pins an older JAVA_HOME, build with `MAVEN_SKIP_RC=1 mvn ...`.

To build the red5 jars, execute the following on the command line:
```sh
mvn -Dmaven.test.skip=true install
```
This will create the jars in the "target" directory of the workspace; this will also skip the unit tests.

To package everything up in an assembly (tarball/zip):
```sh
mvn -Dmaven.test.skip=true clean package -P assemble
```

## TLS (HTTPS, WSS and RTMPS)

| Endpoint | Enabled by default | TLS versions by default |
|----------|--------------------|-------------------------|
| HTTPS and WSS (port 5443) | No: set `secure.enabled=true` in `conf/red5.properties` | TLSv1.3 and TLSv1.2 |
| RTMPS (port 8443) | No: see [RTMPS.md](RTMPS.md) | TLSv1.2 |

HTTPS and RTMPS both use the `rtmps.keystorefile`, `rtmps.keystorepass`, `rtmps.truststorefile` and `rtmps.truststorepass` values from `conf/red5.properties`. HTTPS does not start if the truststore holds no certificate entry.

The HTTPS connector in `conf/jee-container.xml` accepts these `connectionProperties`:

* `protocols`: comma separated, default `TLSv1.2,TLSv1.3`.
* `ciphers`: TLSv1.2 cipher suites. TLSv1.3 suites cannot be restricted per connector.

When upgrading from a release that offered TLSv1.2 only: `protocols` and `ciphers` used to be ignored and now take effect. Add `TLSv1.3` to an existing `protocols` list, make sure `ciphers` names current TLSv1.2 suites, and do not leave `protocols` empty or space separated, or HTTPS will not start.

### CNSA 2.0 oriented TLS profile

Red5 has an opt-in profile that follows NSA's CNSA 2.0 suite as closely as the available libraries allow. **It is not a compliance claim**: ML-DSA-87 certificates do not work yet and RTMPS has no post-quantum key exchange.

With the profile on, for TLS connections in the server's JVM, outbound ones included:

* Bouncy Castle replaces Java's TLS provider.
* Key exchange is limited to `MLKEM1024`, `SecP384r1MLKEM1024` and `secp384r1`.
* Only AES-256-GCM cipher suites with an ephemeral key exchange stay enabled.
* Handshake signatures need SHA-384 or stronger.

Code that asks for another TLS provider by name, native TLS libraries (for example OpenSSL) and anything that sets up TLS before Red5 starts, such as a remote JMX agent, are not covered.

#### Before you turn it on

* **Services that Red5 calls need certificate chains signed with SHA-384 or stronger.** Outbound connections to a SHA-256 signed certificate are refused, and many public authorities sign RSA certificates that way. Check with `openssl x509 -noout -text` and look at `Signature Algorithm`. To allow them, set `-Djdk.tls.client.SignatureSchemes` to a list that includes SHA-256 schemes.
* Red5 still serves your own certificate if it is signed with SHA-256 and the client accepts that, so check it yourself. Clients that insist on CNSA algorithms will reject it.
* Certificate key sizes are not enforced. Use ECDSA P-384, or RSA of at least 3072 bits.
* Clients that support neither ML-KEM-1024 group, which includes many browsers, fall back to classical `secp384r1`. They lose the `X25519MLKEM768` post-quantum protection they get without the profile.
* Clients without `secp384r1`, AES-256-GCM or SHA-384 signatures cannot connect, and services that Red5 calls must support them too.
* RTMPS stays on TLSv1.2 (see [RTMPS.md](RTMPS.md)).
* RTMPE is not covered; it uses DH and RC4 by design.

#### 1. Create a certificate

Use ECDSA P-384. Run these from the Red5 directory; `keytool` asks for a password.

```sh
keytool -genkeypair -alias red5 -keyalg EC -groupname secp384r1 -sigalg SHA384withECDSA -validity 365 \
  -dname "CN=your.host.name" -ext "SAN=dns:your.host.name" -storetype PKCS12 -keystore conf/keystore.p12
keytool -exportcert -rfc -alias red5 -keystore conf/keystore.p12 -file conf/red5.crt
keytool -importcert -noprompt -alias red5 -file conf/red5.crt -storetype PKCS12 -keystore conf/truststore.p12
```

This certificate is self-signed. For production, have a certificate authority sign an ECDSA P-384 key instead.

#### 2. Point Red5 at it

In `conf/red5.properties`:

```properties
secure.enabled=true
rtmps.keystorefile=conf/keystore.p12
rtmps.keystorepass=your-password
rtmps.truststorefile=conf/truststore.p12
rtmps.truststorepass=your-password
```

In `conf/jee-container.xml`, change `keystoreType` and `truststoreType` of the `httpsConnector` from `JKS` to `PKCS12`.

#### 3. Turn the profile on

The profile is selected by the JVM option `-Dred5.tls.profile=cnsa`. Add it through `JAVA_OPTS`, which the startup scripts append to their defaults. Do not use `JVM_OPTS` for this: setting it replaces the default heap and garbage collector options.

Linux and macOS:

```sh
JAVA_OPTS="-Dred5.tls.profile=cnsa" ./red5.sh
```

Linux service (`red5.service`), run `sudo systemctl edit red5`, add the following, then `sudo systemctl restart red5`. This applies only to starts through systemd; running `/etc/init.d/red5` by hand starts without the profile.

```ini
[Service]
Environment="JAVA_OPTS=-Dred5.tls.profile=cnsa"
```

Windows console:

```bat
set "JAVA_OPTS=-Dred5.tls.profile=cnsa"
red5.bat
```

Windows service, from an administrator prompt in the Red5 directory, then restart the service (`prunsrv.exe` may be in the `amd64` subdirectory):

```bat
prunsrv.exe //US//Red5 ++JvmOptions=-Dred5.tls.profile=cnsa
```

#### 4. Check that it is on

The log shows this at startup:

```text
CNSA TLS profile applied, named groups: MLKEM1024,SecP384r1MLKEM1024,secp384r1
```

A normal client must now negotiate AES-256-GCM with a SHA-384 or stronger signature:

```sh
openssl s_client -connect localhost:5443 -tls1_2 </dev/null | grep -E 'Cipher is|Peer signing digest'
```

and one that only offers weaker ciphers must be refused with a handshake error:

```sh
openssl s_client -connect localhost:5443 -tls1_2 -cipher 'AES128:CHACHA20' </dev/null
```

A misspelled profile name aborts startup with `Unknown red5.tls.profile` rather than running without the profile. The exit status can still be 0, so check the log; a service manager may not report the failure.

Your own settings take precedence over the profile's: `-Djdk.tls.namedGroups` for key exchange, and `-Djdk.tls.server.SignatureSchemes` and `-Djdk.tls.client.SignatureSchemes` for signatures. Check them carefully: a mistyped group name does not stop startup. Bouncy Castle logs an error for each client it cannot agree a group with.

## Docker RTMP Integration Test

This repo includes an integration test that:
- starts a Red5 server container
- launches 5 concurrent RTMP publishers via `ffmpeg`
- validates subscriptions with `ffprobe`
- collects logs and checks for handshake / rejection issues

Prerequisites:
- `docker`
- `ffmpeg`
- `ffprobe`
- Java 25 and Maven

Run against the published image (`mondain/red5:latest`):
```sh
mvn -pl tests -Pdocker-integration -Dred5.it.image=mondain/red5:latest -Dred5.it.autoPull=on -DskipTests=false verify
```

Run against your current checkout (build + dockerize local version first):
```sh
bash tests/src/test/resources/scripts/build_local_red5_docker_image.sh red5-local:dev
mvn -pl tests -Pdocker-integration -Dred5.it.image=red5-local:dev -Dred5.it.autoPull=off -DskipTests=false verify
```

Artifacts are written to:
```text
tests/target/rtmp-docker-it/<timestamp>/
```

Key outputs:
- `red5-container.log`: server logs from the container
- `publisher-stream*.log`: per-publisher `ffmpeg` logs
- `ffprobe-stream*.json`: per-stream probe validation
- `handshake-findings.log`: handshake-related findings
- `connection-rejections.log`: connection rejection findings

To build a milestone tarball:
```sh
mvn -Dmilestone.version=1.0.7-M1 clean package -Pmilestone
```

## Older Releases
Visit this page to review release notes from all previous versions [Releases·Red5/red5-server](https://github.com/Red5/red5-server/releases)

## Supporters

[![YourKit](https://www.yourkit.com/images/yklogo.png)](https://www.yourkit.com/java/profiler/)

YourKit supports open source projects with innovative and intelligent tools
for monitoring and profiling Java and .NET applications.

[![Red5](Red5-logo.png)](https://red5pro.com/)

Red5 is a trusted [live streaming solution provider](https://www.red5.net/products/) for developers, startups and enterprises, delivering video, audio, and data with under 250 ms of latency.
