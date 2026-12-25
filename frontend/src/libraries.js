/** Libraries many projects use, to start from without typing. Each is a group and an artifact. */
export const COMMON = [
  {
    topic: 'Web',
    libraries: [
      ['org.springframework.boot', 'spring-boot-starter-webmvc'],
      ['org.springframework.boot', 'spring-boot-starter-webflux'],
      ['com.squareup.okhttp3', 'okhttp'],
      ['org.apache.httpcomponents.client5', 'httpclient5'],
      ['io.netty', 'netty-all'],
    ],
  },
  {
    topic: 'Databases',
    libraries: [
      ['org.springframework.boot', 'spring-boot-starter-data-jpa'],
      ['org.hibernate.orm', 'hibernate-core'],
      ['org.postgresql', 'postgresql'],
      ['com.zaxxer', 'HikariCP'],
      ['org.flywaydb', 'flyway-core'],
    ],
  },
  {
    topic: 'Messages and caches',
    libraries: [
      ['org.springframework.kafka', 'spring-kafka'],
      ['org.apache.kafka', 'kafka-clients'],
      ['org.springframework.boot', 'spring-boot-starter-amqp'],
      ['redis.clients', 'jedis'],
      ['com.github.ben-manes.caffeine', 'caffeine'],
    ],
  },
  {
    topic: 'JSON and documents',
    libraries: [
      ['com.fasterxml.jackson.core', 'jackson-databind'],
      ['com.google.code.gson', 'gson'],
      ['org.mapstruct', 'mapstruct'],
      ['org.apache.poi', 'poi-ooxml'],
      ['org.apache.pdfbox', 'pdfbox'],
    ],
  },
  {
    topic: 'Sign-in and security',
    libraries: [
      ['org.springframework.boot', 'spring-boot-starter-security'],
      ['org.springframework.boot', 'spring-boot-starter-oauth2-client'],
      ['org.springframework.boot', 'spring-boot-starter-oauth2-resource-server'],
      ['org.springframework.boot', 'spring-boot-starter-validation'],
      ['io.jsonwebtoken', 'jjwt-api'],
    ],
  },
  {
    topic: 'Logging and tests',
    libraries: [
      ['ch.qos.logback', 'logback-classic'],
      ['org.apache.logging.log4j', 'log4j-core'],
      ['org.springframework.boot', 'spring-boot-starter-test'],
      ['org.mockito', 'mockito-core'],
      ['org.testcontainers', 'testcontainers'],
    ],
  },
];
