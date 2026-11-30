# Node 24+ 可直接运行 TypeScript，且内置 SQLite，无需编译步骤。
FROM node:26-slim

WORKDIR /app
ENV NODE_ENV=production

COPY package.json package-lock.json ./
RUN npm ci --omit=dev

COPY src ./src

# 数据库文件放在挂载卷里，容器重建后账号数据不丢。
# 目录要先交给 node 用户：服务不以 root 运行，否则写不进新建的卷。
ENV DATABASE_PATH=/data/yisheng.db
RUN mkdir -p /data && chown node:node /data
VOLUME /data
EXPOSE 8787

USER node
CMD ["node", "src/index.ts"]
