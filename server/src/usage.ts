import type { Config } from './config.ts';
import type { DB } from './db.ts';

export interface UsageService {
  usedSeconds(userId: string): number;
  remainingSeconds(userId: string): number;
  /** 这个用户现在不能再用的原因：自己的额度用完，或全站总额度用完；能用时返回 null。 */
  exhausted(userId: string): 'user' | 'global' | null;
  addSeconds(userId: string, seconds: number): void;
  readonly limitSeconds: number;
}

function today(): string {
  return new Date().toISOString().slice(0, 10);
}

export function createUsageService(db: DB, config: Config): UsageService {
  const select = db.prepare('SELECT seconds FROM usage WHERE user_id = ? AND day = ?');
  const upsert = db.prepare(
    `INSERT INTO usage (user_id, day, seconds) VALUES (?, ?, ?)
     ON CONFLICT (user_id, day) DO UPDATE SET seconds = seconds + excluded.seconds`,
  );

  const selectTotal = db.prepare('SELECT COALESCE(SUM(seconds), 0) AS seconds FROM usage WHERE day = ?');

  function usedSeconds(userId: string): number {
    const row = select.get(userId, today()) as { seconds: number } | undefined;
    return row?.seconds ?? 0;
  }

  return {
    limitSeconds: config.dailyLimitSeconds,
    usedSeconds,
    remainingSeconds(userId) {
      return Math.max(0, config.dailyLimitSeconds - usedSeconds(userId));
    },
    exhausted(userId) {
      if (config.dailyLimitSeconds - usedSeconds(userId) <= 0) return 'user';
      if (config.globalDailyLimitSeconds > 0) {
        const total = (selectTotal.get(today()) as { seconds: number }).seconds;
        if (total >= config.globalDailyLimitSeconds) return 'global';
      }
      return null;
    },
    addSeconds(userId, seconds) {
      const whole = Math.max(0, Math.round(seconds));
      if (whole > 0) upsert.run(userId, today(), whole);
    },
  };
}
