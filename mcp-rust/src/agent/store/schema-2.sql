CREATE TABLE script_skills (
    world        TEXT    NOT NULL,
    name         TEXT    NOT NULL,
    description  TEXT    NOT NULL DEFAULT '',
    code         TEXT    NOT NULL,
    runs         INTEGER NOT NULL DEFAULT 0,
    last_ok      INTEGER,
    last_run_at  INTEGER,
    created_at   INTEGER NOT NULL,
    updated_at   INTEGER NOT NULL,
    PRIMARY KEY (world, name)
  ) WITHOUT ROWID;
