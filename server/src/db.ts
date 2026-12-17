import { mkdirSync } from 'node:fs';
import { dirname } from 'node:path';
import { DatabaseSync } from 'node:sqlite';

export type DB = DatabaseSync;

const SCHEMA = `
CREATE TABLE IF NOT EXISTS users (
  id            TEXT PRIMARY KEY,
  email         TEXT UNIQUE COLLATE NOCASE,
  password_hash TEXT,
  apple_sub     TEXT UNIQUE,
  display_name  TEXT,
  created_at    INTEGER NOT NULL,
  -- 被管理员封禁的时刻；没被封禁时为空
  disabled_at   INTEGER,
  -- 管理员给这个用户单独设置的每日额度（秒）；为空表示沿用全局默认值
  daily_limit_seconds INTEGER,
  is_admin      INTEGER NOT NULL DEFAULT 0,
  -- 这个时刻（毫秒）之前签发的 access token 一律不认：改密码、封禁时设置
  tokens_valid_after INTEGER
);

CREATE TABLE IF NOT EXISTS refresh_tokens (
  id         TEXT PRIMARY KEY,
  user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  family_id  TEXT NOT NULL,
  token_hash TEXT NOT NULL UNIQUE,
  expires_at INTEGER NOT NULL,
  revoked_at INTEGER,
  -- 因为换发了新令牌而作废的时刻；退出登录等主动作废时为空
  replaced_at INTEGER,
  created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS refresh_tokens_user ON refresh_tokens(user_id);
CREATE INDEX IF NOT EXISTS refresh_tokens_family ON refresh_tokens(family_id);

CREATE TABLE IF NOT EXISTS password_resets (
  id         TEXT PRIMARY KEY,
  user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  code_hash  TEXT NOT NULL,
  expires_at INTEGER NOT NULL,
  attempts   INTEGER NOT NULL DEFAULT 0,
  used_at    INTEGER
);
CREATE INDEX IF NOT EXISTS password_resets_user ON password_resets(user_id);

-- 每个用户每天（UTC）已使用的传译秒数
CREATE TABLE IF NOT EXISTS usage (
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  day     TEXT NOT NULL,
  seconds INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (user_id, day)
);
CREATE INDEX IF NOT EXISTS usage_day ON usage(day);

-- 直连路线签发的短期令牌；客户端在会话结束后回报时长
CREATE TABLE IF NOT EXISTS mints (
  id               TEXT PRIMARY KEY,
  user_id          TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  created_at       INTEGER NOT NULL,
  reported_seconds INTEGER
);
`;

/** 给旧版本建的库补上后来新增的列。 */
function migrate(db: DB): void {
  addMissingColumns(db, 'refresh_tokens', { replaced_at: 'INTEGER' });
  addMissingColumns(db, 'users', {
    disabled_at: 'INTEGER',
    daily_limit_seconds: 'INTEGER',
    is_admin: 'INTEGER NOT NULL DEFAULT 0',
    tokens_valid_after: 'INTEGER',
  });
}

function addMissingColumns(db: DB, table: string, columns: Record<string, string>): void {
  const existing = new Set(
    (db.prepare(`PRAGMA table_info(${table})`).all() as { name: string }[]).map((column) => column.name),
  );
  for (const [name, definition] of Object.entries(columns)) {
    if (!existing.has(name)) db.exec(`ALTER TABLE ${table} ADD COLUMN ${name} ${definition}`);
  }
}

export function openDatabase(path: string): DB {
  if (path !== ':memory:') {
    mkdirSync(dirname(path), { recursive: true });
  }
  const db = new DatabaseSync(path);
  db.exec('PRAGMA journal_mode = WAL; PRAGMA foreign_keys = ON; PRAGMA busy_timeout = 5000;');
  db.exec(SCHEMA);
  migrate(db);
  return db;
}
