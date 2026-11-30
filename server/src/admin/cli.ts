/**
 * 授予 / 取消管理员身份。只能在服务器上运行——能登上服务器的人才能决定谁是管理员。
 *
 *   本机：    npm run admin -- grant you@example.com
 *   Docker：  docker exec yisheng node src/admin/cli.ts grant you@example.com
 *
 *   grant <邮箱>   设为管理员（账号要先在 App 里注册好）
 *   revoke <邮箱>  取消管理员
 *   list           列出所有管理员
 *
 * 改动立刻生效，不需要重启服务。
 */
import { databasePath } from '../config.ts';
import { openDatabase } from '../db.ts';

const [command, rawEmail] = process.argv.slice(2);
const email = rawEmail?.trim().toLowerCase();

function fail(message: string): never {
  console.error(message);
  process.exit(1);
}

const db = openDatabase(databasePath());
try {
  if (command === 'list') {
    const admins = db.prepare('SELECT email FROM users WHERE is_admin = 1 ORDER BY email').all() as {
      email: string | null;
    }[];
    if (admins.length === 0) console.log('还没有管理员。用 grant <邮箱> 设置一个。');
    for (const admin of admins) console.log(admin.email ?? '（没有邮箱的账号）');
  } else if ((command === 'grant' || command === 'revoke') && email) {
    const user = db.prepare('SELECT id, password_hash, is_admin FROM users WHERE email = ?').get(email) as
      | { id: string; password_hash: string | null; is_admin: number }
      | undefined;
    if (!user) fail(`没有找到邮箱为 ${email} 的账号。请先在 App 里用这个邮箱注册。`);

    const grant = command === 'grant';
    db.prepare('UPDATE users SET is_admin = ? WHERE id = ?').run(grant ? 1 : 0, user.id);
    console.log(grant ? `${email} 现在是管理员了。` : `${email} 不再是管理员。`);
    if (grant && !user.password_hash) {
      console.log('注意：这个账号没有密码（是用 Apple 登录创建的），而管理后台只能用邮箱和密码登录。');
    }
  } else {
    fail('用法：grant <邮箱> | revoke <邮箱> | list');
  }
} finally {
  db.close();
}
