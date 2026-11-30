-- Event publication registry of Spring Modulith 2.1.3 (spring-modulith-events-jdbc, schemas/v2/schema-mysql.sql):
-- each statistics refresh event is written here in the transaction of the change, and stays until the message has
-- been sent to the queue (then deleted, spring.modulith.events.completion-mode=delete), so a failed send is sent
-- again later. Upper-case name as Modulith's queries spell it: MySQL table names are case-sensitive on Linux.
-- Version 4.1 so it sits after V4 without renumbering the migrations of later branches (V5, V6).
CREATE TABLE EVENT_PUBLICATION (
    ID                     VARCHAR(36)   NOT NULL,
    LISTENER_ID            VARCHAR(512)  NOT NULL,
    EVENT_TYPE             VARCHAR(512)  NOT NULL,
    SERIALIZED_EVENT       VARCHAR(4000) NOT NULL,
    PUBLICATION_DATE       TIMESTAMP(6)  NOT NULL,
    COMPLETION_DATE        TIMESTAMP(6)  NULL DEFAULT NULL,
    STATUS                 VARCHAR(20),
    COMPLETION_ATTEMPTS    INT,
    LAST_RESUBMISSION_DATE TIMESTAMP(6)  NULL DEFAULT NULL,
    CONSTRAINT pk_event_publication PRIMARY KEY (ID),
    INDEX event_publication_by_completion_date_idx (COMPLETION_DATE)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
