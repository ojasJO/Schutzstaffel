# Dedicated JVM server

Build the distribution from the repository root with JDK 21.

```sh
./gradlew -PserverOnly=true :dedicated:test :dedicated:installDist
./gradlew -PserverOnly=true :dedicated:dependencies --configuration runtimeClasspath
```

On Windows use `gradlew.bat`. The distribution is under `dedicated/build/install/dedicated`. Run its `bin/dedicated` or `bin/dedicated.bat` launcher after setting the environment below.

| Setting | Default | Purpose |
| --- | --- | --- |
| `CAMERA_MATCH_BIND` | `127.0.0.1` | Listener interface. Use an address reachable by the test phones for device play |
| `CAMERA_MATCH_PORT` | `8443` | TCP listener port. Use `0` to choose a free port and read it from the startup log |
| `CAMERA_MATCH_KEYSTORE` | Required | External PKCS#12 keystore with the private key, server certificate, and chain |
| `CAMERA_MATCH_KEYSTORE_PASSWORD_FILE` | Choose one password source | A readable UTF-8 password file. A trailing line ending is allowed |
| `CAMERA_MATCH_KEYSTORE_PASSWORD` | Choose one password source | Alternative password environment variable supplied by the host |
| `CAMERA_MATCH_MAX_ROOMS` | `32` | Maximum live rooms |
| `CAMERA_MATCH_MAX_PEERS` | `64` | Maximum simultaneous TLS connections |
| `CAMERA_MATCH_LOBBY_TTL_SECONDS` | `180` | Inactive lobby expiry |
| `CAMERA_MATCH_RESULTS_TTL_SECONDS` | `60` | Results expiry |

Use the certificate's hostname in the Android Internet screen and make sure that name resolves to the test server from both phones. The dedicated client performs TLS hostname and certificate validation. Use a chain trusted by the Android app. On an isolated test network, a DNS name can resolve to a private address while still matching a trusted certificate. The desktop loopback tests generate a temporary local certificate and load that certificate into their own test trust store.

For a local container, build from the repository root, then mount the keystore and password file read-only. Make both files readable by UID 10001 inside the container.

```sh
docker build -f dedicated/Dockerfile -t camera-match-server:dev .
docker run --rm -p 127.0.0.1:8443:8443 \
  --mount type=bind,source=/path/to/tls-directory,target=/run/camera-match,readonly \
  -e CAMERA_MATCH_KEYSTORE=/run/camera-match/server.p12 \
  -e CAMERA_MATCH_KEYSTORE_PASSWORD_FILE=/run/camera-match/password \
  camera-match-server:dev
```

The server accepts framed gameplay messages over TCP with TLS. It keeps room and player state in memory and periodically reports room count, peer count, and JVM heap usage. Stop it with Ctrl+C or the container stop signal. Active rooms end on shutdown.
