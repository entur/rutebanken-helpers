# Rutebanken-helpers [![Build](https://github.com/entur/rutebanken-helpers/actions/workflows/push.yml/badge.svg)](https://github.com/entur/rutebanken-helpers/actions/workflows/push.yml) [![Maven Central](https://img.shields.io/maven-central/v/org.entur.ror.helpers/helper)](https://central.sonatype.com/artifact/org.entur.ror.helpers/helper) [![License: EUPL v1.2](https://img.shields.io/badge/License-EUPL_v1.2-blue.svg)](https://joinup.ec.europa.eu/software/page/eupl) [![Java](https://img.shields.io/badge/Java-17%2B-orange)](https://adoptium.net/)

A collection of shared Java libraries for reuse across Entur's route database, journey planning, and organizational management projects.

**License**: EUPL v1.2 | **Build**: Maven | **Java**: 17+

---

## Modules

| Module | Description |
|--------|-------------|
| [storage](storage/README.md) | Core blob storage abstraction interface |
| [storage-aws-s3](storage-aws-s3/README.md) | AWS S3 implementation of blob storage |
| [storage-gcp-gcs](storage-gcp-gcs/README.md) | Google Cloud Storage implementation of blob storage |
| [hazelcast4-helper](hazelcast4-helper/README.md) | Distributed caching via Hazelcast for Kubernetes |
| [calendar-helper](calendar-helper/README.md) | Calendar pattern analysis from date sets |
| [organisation](organisation/README.md) | Role-based authorization and JWT role extraction |
| [oauth2-resource-server](oauth2-resource-server/README.md) | JWT validation for a resource server: multi-issuer support, audience validation, user information. No HTTP client |
| [oauth2](oauth2/README.md) | Authorized `WebClient`s with OAuth2 client credentials. Also brings oauth2-resource-server, for compatibility: prefer oauth2-resource-server for token validation |
| [permission-store-core](permission-store-core/README.md) | Baba types and extension point, no HTTP client |
| [permission-store-proxy](permission-store-proxy/README.md) | Baba API integration for user/role management |
| [slack](slack/README.md) | Slack webhook notification service |
| [entur-google-pubsub](entur-google-pubsub/README.md) | Google Cloud Pub/Sub base configuration |
| [stopplace-changelog](stopplace-changelog/README.md) | Kafka-based stop place event streaming |
| [stopplace-changelog-starter](stopplace-changelog-starter/README.md) | Spring Boot auto-configuration for stop place changelog |

---

## Dependency Graph

```
permission-store-core
  ├── organisation
  └── oauth2-resource-server

permission-store-proxy
  ├── permission-store-core
  ├── organisation
  └── oauth2-resource-server

oauth2
  ├── oauth2-resource-server
  └── organisation

oauth2-resource-server
  └── organisation

stopplace-changelog-starter
  └── stopplace-changelog

storage-aws-s3
  └── storage (interface)

storage-gcp-gcs
  └── storage (interface)
```

---

## Adding a Dependency

```xml
<dependency>
    <groupId>org.entur.ror.helpers</groupId>
    <artifactId>MODULE_NAME</artifactId>
    <version>VERSION</version>
</dependency>
```

Replace `MODULE_NAME` with the desired module (e.g., `oauth2`, `organisation`, `storage-gcp-gcs`) and `VERSION` with the current release version.

---

## Releasing

Pushes to `master` only build. To publish a release to Maven Central, open
[Actions > Release to Maven Central](https://github.com/entur/rutebanken-helpers/actions/workflows/release.yml),
click **Run workflow** and choose the increment:

| From `1.2.3-SNAPSHOT` | Releases | Next version |
|---|---|---|
| `patch` (default) | 1.2.3 | 1.2.4-SNAPSHOT |
| `minor` | 1.3.0 | 1.3.1-SNAPSHOT |
| `major` | 2.0.0 | 2.0.1-SNAPSHOT |

The workflow commits both versions to `master` and tags the release. Do not change the version in `pom.xml` by hand.

---

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).
