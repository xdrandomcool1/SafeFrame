# syntax=docker/dockerfile:1
FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY tsconfig.json tsconfig.build.json ./
COPY src ./src
RUN npm run build && npm prune --omit=dev

FROM node:22-alpine
ENV NODE_ENV=production
WORKDIR /app
COPY --from=build /app/node_modules ./node_modules
COPY --from=build /app/dist ./dist
COPY drizzle ./drizzle
# The download page and the operator's upload page (relay 1.9.0). Resolved as dist/../web.
COPY web ./web
# The dispatcher demo's public POI data (GET /api/pois). Resolved as dist/../data.
COPY data ./data
COPY package.json ./
USER node
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=3s CMD wget -qO- http://127.0.0.1:8080/health || exit 1
# Migrations run before the server starts; both are idempotent.
CMD ["sh", "-c", "node dist/database/run-db-migrations.js && node dist/start-server.js"]
