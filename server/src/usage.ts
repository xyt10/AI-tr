import type { Config } from './config.ts';
import type { DB } from './db.ts';

export interface UsageService {
  usedSeconds(userId: string): number;
  /** 这个用户每天能用多少秒：管理员单独设置过就用那个值，否则是全局默认值。 */
  limitSeconds(userId: string): number;
  remainingSeconds(userId: string): number;
  /** 这个用户现在不能再用的原因：自己的额度用完，或全站总额度用完；能用时返回 null。 */
  exhausted(userId: string): 'user' | 'global' | null;
  addSeconds(userId: string, seconds: number): void;
}

/** 用量按 UTC 日期分天记。`daysAgo` 为 0 是今天。 */
export function usageDay(daysAgo = 0): string {
  return new Date(Date.now() - daysAgo * 24 * 60 * 60 * 1000).toISOString().slice(0, 10);
}

export function createUsageService(db: DB, config: Config): UsageService {
  const select = db.prepare('SELECT seconds FROM usage WHERE user_id = ? AND day = ?');
  const upsert = db.prepare(
    `INSERT INTO usage (user_id, day, seconds) VALUES (?, ?, ?)
     ON CONFLICT (user_id, day) DO UPDATE SET seconds = seconds + excluded.seconds`,
  );

  const selectTotal = db.prepare('SELECT COALESCE(SUM(seconds), 0) AS seconds FROM usage WHERE day = ?');
  const selectLimit = db.prepare('SELECT daily_limit_seconds FROM users WHERE id = ?');

  function usedSeconds(userId: string): number {
    const row = select.get(userId, usageDay()) as { seconds: number } | undefined;
    return row?.seconds ?? 0;
  }

  function limitSeconds(userId: string): number {
    const row = selectLimit.get(userId) as { daily_limit_seconds: number | null } | undefined;
    return row?.daily_limit_seconds ?? config.dailyLimitSeconds;
  }

  return {
    usedSeconds,
    limitSeconds,
    remainingSeconds(userId) {
      return Math.max(0, limitSeconds(userId) - usedSeconds(userId));
    },
    exhausted(userId) {
      if (limitSeconds(userId) - usedSeconds(userId) <= 0) return 'user';
      // 全站上限是每天账单的硬顶，单独调高某个人的额度也不能越过它。
      if (config.globalDailyLimitSeconds > 0) {
        const total = (selectTotal.get(usageDay()) as { seconds: number }).seconds;
        if (total >= config.globalDailyLimitSeconds) return 'global';
      }
      return null;
    },
    addSeconds(userId, seconds) {
      const whole = Math.max(0, Math.round(seconds));
      if (whole > 0) upsert.run(userId, usageDay(), whole);
    },
  };
}
