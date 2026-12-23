# HTTP GET request mapper

This mapper uses a custom mapper to add a result from an external service (HTTP GET resquest) to user's tokens.

## Build

```bash
mvn clean install -Drevision=26.8.4 -Djava.version=21
```

Both variables are required:

- `revision`: the Keycloak version to build against, also used as the version of the generated JAR. It must match the version of your Keycloak server.
- `java.version`: the target Java version.

Keep the `clean` goal: when only `revision` changes, Maven does not recompile the sources, so an incompatibility with the new Keycloak version would only show up at runtime.

Copy the generated JAR from the `deployments/` directory to the `providers/` directory of Keycloak. Restart Keycloak.

## Run

```bash
docker compose up -d
```

This starts Keycloak on http://127.0.0.1:8080 with the generated JAR. Set the name of your JAR in the `volumes` of `docker-compose.yml` first: it contains the version given by `revision`.

## Usage


Create a custom scope :

![image.png](assets/image1.png)

with a our custom mapper :

![image.png](assets/image.png)


In URI, you can have placeholders :

- $userID : replaces with the user id (sub)
- $userName : replaces with the username
- $userEmail : replaces with the user email

The value of each placeholder used by the URI is checked. The service is not called when the value is missing, or contains a space or one of the characters ``/ ? # & % $ ; \ " < > { } | ^ ` [ ]``, or when the email is not of the form `name@domain`. The login goes on, the claim has no value, and an error is logged. A `+` is sent as `%2B`, otherwise the service would read a space.

"field to map" extracts the field from the response (json format) and adds it to the token.

## Tests

```bash
mvn clean test -Drevision=26.8.4 -Djava.version=21
```

The tests also run during the build. They check the values accepted and refused in the URI, the call to the service, against a local HTTP server, and the claim added to each kind of token. They also check that the classes implement the API of the Keycloak version given by `revision`.
