import { readFileSync } from 'node:fs';
import type { FastifyInstance, FastifyReply } from 'fastify';
import { z } from 'zod';
import type { AppContext } from '../context.ts';
import { requireAdmin } from '../context.ts';
import { HttpError } from '../errors.ts';
import { usageDay } from '../usage.ts';

/** 用量统计回看多少天。 */
const HISTORY_DAYS = 30;

const listQuery = z.object({
  q: z.string().trim().max(254).default(''),
  status: z.enum(['all', 'disabled']).default('all'),
  sort: z.enum(['created', 'today', 'month', 'email']).default('created'),
  offset: z.coerce.number().int().min(0).default(0),
  limit: z.coerce.number().int().min(1).max(100).default(50),
});
const userParams = z.object({ id: z.string().min(1).max(64) });
const patchBody = z
  .object({
    disabled: z.boolean().optional(),
    /** 每日额度，单位分钟；null 表示恢复成全局默认值。一天只有 1440 分钟。 */
    dailyLimitMinutes: z
      .number('额度必须是数字')
      .int('额度必须是整数分钟')
      .min(0, '额度不能小于 0')
      .max(1440, '额度不能超过 1440 分钟（一整天）')
      .nullable()
      .optional(),
  })
  .refine((body) => body.disabled !== undefined || body.dailyLimitMinutes !== undefined, '没有要修改的内容');

// 排序字段只能从这张表里取，不会把请求里的字符串拼进 SQL。
const ORDER_BY = {
  created: 'u.created_at DESC',
  today: 'today_seconds DESC, u.created_at DESC',
  month: 'month_seconds DESC, u.created_at DESC',
  email: 'u.email IS NULL, u.email COLLATE NOCASE ASC',
} as const;

interface UserRow {
  id: string;
  email: string | null;
  display_name: string | null;
  has_password: number;
  apple_linked: number;
  created_at: number;
  disabled_at: number | null;
  daily_limit_seconds: number | null;
  is_admin: number;
  today_seconds: number;
  month_seconds: number;
  last_day: string | null;
}

const USER_COLUMNS = `
  u.id, u.email, u.display_name, u.created_at, u.disabled_at, u.daily_limit_seconds, u.is_admin,
  u.password_hash IS NOT NULL AS has_password,
  u.apple_sub IS NOT NULL AS apple_linked,
  COALESCE((SELECT seconds FROM usage WHERE user_id = u.id AND day = :today), 0) AS today_seconds,
  COALESCE((SELECT SUM(seconds) FROM usage WHERE user_id = u.id AND day >= :since), 0) AS month_seconds,
  (SELECT MAX(day) FROM usage WHERE user_id = u.id) AS last_day`;

/** 页面本身不含任何数据，数据都要带管理员令牌另外请求，所以这三个文件可以公开。 */
const ASSETS = {
  'index.html': 'text/html; charset=utf-8',
  'app.css': 'text/css; charset=utf-8',
  'app.js': 'text/javascript; charset=utf-8',
} as const;
type AssetName = keyof typeof ASSETS;

/**
 * 只允许加载本站的脚本和样式、只允许向本站发请求：
 * 即使页面上哪里漏了转义，注入的脚本也跑不起来，令牌也发不到别的网站去。
 */
const CONTENT_SECURITY_POLICY = [
  "default-src 'none'",
  "script-src 'self'",
  "style-src 'self'",
  "connect-src 'self'",
  "img-src 'self' data:",
  "base-uri 'none'",
  "form-action 'none'",
  "frame-ancestors 'none'",
].join('; ');

/**
 * 管理后台：`/admin` 是一张网页，`/admin/api/*` 是它调用的接口。
 * 谁是管理员记在数据库里，只能在服务器上用命令授予（见 cli.ts），接口里没有任何提权的入口。
 */
export function registerAdminRoutes(app: FastifyInstance, ctx: AppContext): void {
  const { db, config, usage, relays, tokens } = ctx;

  // region 页面

  const readAsset = (name: AssetName) => readFileSync(new URL(`./public/${name}`, import.meta.url));
  const cached = new Map<AssetName, Buffer>();
  function asset(name: AssetName): Buffer {
    // 开发时每次都重新读，改完页面刷新浏览器就能看到。
    if (config.env === 'development') return readAsset(name);
    let content = cached.get(name);
    if (!content) cached.set(name, (content = readAsset(name)));
    return content;
  }

  function sendAsset(reply: FastifyReply, name: AssetName) {
    return reply
      .header('Content-Type', ASSETS[name])
      .header('Content-Security-Policy', CONTENT_SECURITY_POLICY)
      .header('X-Content-Type-Options', 'nosniff')
      .header('X-Frame-Options', 'DENY')
      .header('Referrer-Policy', 'no-referrer')
      .header('Cache-Control', 'no-cache')
      .send(asset(name));
  }

  app.get('/admin', (_request, reply) => sendAsset(reply, 'index.html'));
  app.get('/admin/', (_request, reply) => sendAsset(reply, 'index.html'));
  app.get('/admin/app.css', (_request, reply) => sendAsset(reply, 'app.css'));
  app.get('/admin/app.js', (_request, reply) => sendAsset(reply, 'app.js'));

  // endregion

  // region 接口

  const selectUser = db.prepare(`SELECT ${USER_COLUMNS} FROM users u WHERE u.id = :id`);

  function present(row: UserRow, online: number) {
    return {
      id: row.id,
      email: row.email,
      displayName: row.display_name,
      hasPassword: row.has_password === 1,
      appleLinked: row.apple_linked === 1,
      isAdmin: row.is_admin === 1,
      createdAt: new Date(row.created_at).toISOString(),
      disabledAt: row.disabled_at === null ? null : new Date(row.disabled_at).toISOString(),
      /** 管理员单独设置的额度；null 表示用的是默认值。 */
      customLimitSeconds: row.daily_limit_seconds,
      limitSeconds: row.daily_limit_seconds ?? config.dailyLimitSeconds,
      todaySeconds: row.today_seconds,
      monthSeconds: row.month_seconds,
      /** 最近一次有用量的日期（UTC）。 */
      lastActiveDay: row.last_day,
      /** 正在进行的中转会话数。 */
      online,
    };
  }

  function findUser(id: string): UserRow {
    const row = selectUser.get({ id, today: usageDay(), since: usageDay(HISTORY_DAYS - 1) }) as
      | UserRow
      | undefined;
    if (!row) throw new HttpError(404, 'not_found', '用户不存在');
    return row;
  }

  /** 封禁和删除都不能对管理员做：免得把自己锁在门外，也免得一个管理员踢掉另一个。 */
  function assertNotAdmin(row: UserRow, action: string): void {
    if (row.is_admin === 1) {
      throw new HttpError(
        400,
        'target_is_admin',
        `不能${action}管理员账号。确实需要的话，先在服务器上用命令取消对方的管理员身份`,
      );
    }
  }

  /** 把 `[from, today]` 的每一天都列出来，没有用量的日子补 0。 */
  function fillDays<T extends { day: string }>(rows: T[], empty: (day: string) => T): T[] {
    const byDay = new Map(rows.map((row) => [row.day, row]));
    const days: T[] = [];
    for (let ago = HISTORY_DAYS - 1; ago >= 0; ago -= 1) {
      const day = usageDay(ago);
      days.push(byDay.get(day) ?? empty(day));
    }
    return days;
  }

  app.addHook('onSend', async (request, reply) => {
    // 接口返回的是用户资料，不许浏览器或中间代理缓存。
    if (request.url.startsWith('/admin/api/')) reply.header('Cache-Control', 'no-store');
  });

  app.get('/admin/api/overview', async (request) => {
    const adminId = await requireAdmin(ctx, request);
    const today = usageDay();
    const since = usageDay(HISTORY_DAYS - 1);

    const users = db
      .prepare(
        `SELECT COUNT(*) AS total,
                COALESCE(SUM(disabled_at IS NOT NULL), 0) AS disabled,
                COALESCE(SUM(created_at >= :dayStart), 0) AS new_today
         FROM users`,
      )
      .get({ dayStart: Date.parse(`${today}T00:00:00Z`) }) as {
      total: number;
      disabled: number;
      new_today: number;
    };
    const days = db
      .prepare(
        `SELECT day, SUM(seconds) AS seconds, COUNT(*) AS users
         FROM usage WHERE day >= ? GROUP BY day`,
      )
      .all(since) as unknown as { day: string; seconds: number; users: number }[];
    const filled = fillDays(days, (day) => ({ day, seconds: 0, users: 0 }));
    const todayRow = filled[filled.length - 1]!;

    const online = relays.counts();
    const admin = db.prepare('SELECT email FROM users WHERE id = ?').get(adminId) as { email: string | null };

    return {
      admin: { id: adminId, email: admin.email },
      /** 今天的日期（UTC）。用量按 UTC 分天，额度在 UTC 零点重置。 */
      day: today,
      users: {
        total: users.total,
        disabled: users.disabled,
        newToday: users.new_today,
        activeToday: todayRow.users,
      },
      usage: {
        todaySeconds: todayRow.seconds,
        /** 全站每日上限；0 表示没有设上限。 */
        globalLimitSeconds: config.globalDailyLimitSeconds,
        defaultLimitSeconds: config.dailyLimitSeconds,
      },
      sessions: {
        active: [...online.values()].reduce((sum, count) => sum + count, 0),
        users: online.size,
      },
      days: filled,
    };
  });

  app.get('/admin/api/users', async (request) => {
    await requireAdmin(ctx, request);
    const query = listQuery.parse(request.query);

    // 用户输入里的 % 和 _ 当作普通字符，而不是通配符。
    const pattern = `%${query.q.replace(/[\\%_]/g, '\\$&')}%`;
    const where = `
      (:q = '' OR u.email LIKE :pattern ESCAPE '\\' OR u.display_name LIKE :pattern ESCAPE '\\' OR u.id = :q)
      AND (:status = 'all' OR u.disabled_at IS NOT NULL)`;
    const filter = { q: query.q, pattern, status: query.status };

    const total = (
      db.prepare(`SELECT COUNT(*) AS total FROM users u WHERE ${where}`).get(filter) as { total: number }
    ).total;
    const rows = db
      .prepare(
        `SELECT ${USER_COLUMNS} FROM users u WHERE ${where}
         ORDER BY ${ORDER_BY[query.sort]} LIMIT :limit OFFSET :offset`,
      )
      .all({
        ...filter,
        today: usageDay(),
        since: usageDay(HISTORY_DAYS - 1),
        limit: query.limit,
        offset: query.offset,
      }) as unknown as UserRow[];

    const online = relays.counts();
    return {
      total,
      offset: query.offset,
      limit: query.limit,
      users: rows.map((row) => present(row, online.get(row.id) ?? 0)),
    };
  });

  app.get('/admin/api/users/:id', async (request) => {
    await requireAdmin(ctx, request);
    const { id } = userParams.parse(request.params);
    const row = findUser(id);

    const days = db
      .prepare('SELECT day, seconds FROM usage WHERE user_id = ? AND day >= ?')
      .all(id, usageDay(HISTORY_DAYS - 1)) as unknown as { day: string; seconds: number }[];

    return {
      user: present(row, relays.counts().get(id) ?? 0),
      days: fillDays(days, (day) => ({ day, seconds: 0 })),
    };
  });

  app.patch('/admin/api/users/:id', async (request) => {
    const adminId = await requireAdmin(ctx, request);
    const { id } = userParams.parse(request.params);
    const body = patchBody.parse(request.body);
    const row = findUser(id);

    if (body.disabled === true && row.disabled_at === null) {
      assertNotAdmin(row, '封禁');
      db.prepare('UPDATE users SET disabled_at = ? WHERE id = ?').run(Date.now(), id);
      // 三件事合起来才是“立刻生效”：断开正在进行的传译、作废所有设备的登录、之后的请求一律拒绝。
      relays.closeUser(id);
      tokens.revokeAllForUser(id);
      request.log.info({ admin: adminId, user: id }, '管理员封禁了用户');
    } else if (body.disabled === false && row.disabled_at !== null) {
      db.prepare('UPDATE users SET disabled_at = NULL WHERE id = ?').run(id);
      request.log.info({ admin: adminId, user: id }, '管理员解封了用户');
    }

    if (body.dailyLimitMinutes !== undefined) {
      const seconds = body.dailyLimitMinutes === null ? null : body.dailyLimitMinutes * 60;
      db.prepare('UPDATE users SET daily_limit_seconds = ? WHERE id = ?').run(seconds, id);
      // 调低额度不用主动断线：中转每 10 秒核一次额度，超了自己会断。
      request.log.info({ admin: adminId, user: id, seconds }, '管理员调整了用户额度');
    }

    return { user: present(findUser(id), relays.counts().get(id) ?? 0) };
  });

  app.delete('/admin/api/users/:id', async (request, reply) => {
    const adminId = await requireAdmin(ctx, request);
    const { id } = userParams.parse(request.params);
    assertNotAdmin(findUser(id), '删除');

    // 和用户自己注销账号一样：先断开传译（结算用量时账号必须还在），再连同所有关联数据一起删掉。
    relays.closeUser(id);
    db.prepare('DELETE FROM users WHERE id = ?').run(id);
    request.log.info({ admin: adminId, user: id }, '管理员删除了用户');
    reply.code(204);
  });

  // endregion
}
