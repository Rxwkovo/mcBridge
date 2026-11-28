CREATE TABLE memories (
    id           INTEGER PRIMARY KEY,
    world        TEXT    NOT NULL,
    kind         TEXT    NOT NULL,
    title        TEXT    NOT NULL,
    body         TEXT    NOT NULL DEFAULT '',
    tags         TEXT    NOT NULL DEFAULT '',
    dim          TEXT,
    x            INTEGER,
    y            INTEGER,
    z            INTEGER,
    data         TEXT,
    fingerprint  TEXT,
    importance   REAL    NOT NULL DEFAULT 0.5,
    status       TEXT    NOT NULL DEFAULT 'valid',
    auto         INTEGER NOT NULL DEFAULT 0,
    created_at   INTEGER NOT NULL,
    updated_at   INTEGER NOT NULL,
    observed_at  INTEGER NOT NULL
  );
  CREATE INDEX memories_world_kind ON memories(world, kind);
  CREATE INDEX memories_world_pos ON memories(world, dim, x, z);

  CREATE VIRTUAL TABLE memories_fts USING fts5(
    title, body, tags,
    content='memories', content_rowid='id',
    tokenize='unicode61 remove_diacritics 2'
  );
  CREATE TRIGGER memories_ai AFTER INSERT ON memories BEGIN
    INSERT INTO memories_fts(rowid, title, body, tags) VALUES (new.id, new.title, new.body, new.tags);
  END;
  CREATE TRIGGER memories_ad AFTER DELETE ON memories BEGIN
    INSERT INTO memories_fts(memories_fts, rowid, title, body, tags) VALUES ('delete', old.id, old.title, old.body, old.tags);
  END;
  CREATE TRIGGER memories_au AFTER UPDATE OF title, body, tags ON memories BEGIN
    INSERT INTO memories_fts(memories_fts, rowid, title, body, tags) VALUES ('delete', old.id, old.title, old.body, old.tags);
    INSERT INTO memories_fts(rowid, title, body, tags) VALUES (new.id, new.title, new.body, new.tags);
  END;

  CREATE TABLE goals (
    id          INTEGER PRIMARY KEY,
    world       TEXT    NOT NULL,
    parent_id   INTEGER REFERENCES goals(id) ON DELETE CASCADE,
    title       TEXT    NOT NULL,
    detail      TEXT    NOT NULL DEFAULT '',
    done_when   TEXT    NOT NULL DEFAULT '',
    status      TEXT    NOT NULL DEFAULT 'pending',
    priority    INTEGER NOT NULL DEFAULT 0,
    outcome     TEXT    NOT NULL DEFAULT '',
    created_at  INTEGER NOT NULL,
    updated_at  INTEGER NOT NULL
  );
  CREATE INDEX goals_world ON goals(world, parent_id);

  CREATE TABLE chunks (
    world       TEXT    NOT NULL,
    dim         TEXT    NOT NULL,
    cx          INTEGER NOT NULL,
    cz          INTEGER NOT NULL,
    surface_y   INTEGER,
    biome       TEXT,
    counts      TEXT    NOT NULL DEFAULT '{}',
    first_seen  INTEGER NOT NULL,
    seen_at     INTEGER NOT NULL,
    PRIMARY KEY (world, dim, cx, cz)
  ) WITHOUT ROWID;

  CREATE TABLE kv (
    world  TEXT NOT NULL,
    key    TEXT NOT NULL,
    value  TEXT NOT NULL,
    PRIMARY KEY (world, key)
  ) WITHOUT ROWID;
