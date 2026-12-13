CREATE TABLE cloud_invocation_budget (
    singleton_id SMALLINT PRIMARY KEY CHECK (singleton_id = 1),
    usage_month DATE,
    used_count INTEGER NOT NULL CHECK (used_count >= 0)
);

INSERT INTO cloud_invocation_budget (singleton_id, usage_month, used_count)
VALUES (1, NULL, 0);
