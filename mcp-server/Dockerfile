# slim (glibc) instead of alpine: better-sqlite3 ships glibc prebuilds, no toolchain needed
FROM node:22-bookworm-slim AS build
WORKDIR /app
COPY package.json package-lock.json ./
COPY mcp-server/package.json ./mcp-server/
COPY connector/package.json ./connector/
RUN npm ci
COPY tsconfig.base.json tsconfig.json ./
COPY mcp-server/tsconfig.json ./mcp-server/
COPY mcp-server/src ./mcp-server/src
COPY mcp-server/scripts ./mcp-server/scripts
RUN npm run build -w @mc-ai-mcp/server

FROM node:22-bookworm-slim
WORKDIR /app
ENV NODE_ENV=production
COPY --from=build /app/package.json ./package.json
COPY --from=build /app/node_modules ./node_modules
COPY --from=build /app/mcp-server/package.json ./mcp-server/package.json
COPY --from=build /app/mcp-server/dist ./mcp-server/dist
ENV MCP_PORT=8765
EXPOSE 8765
USER node
CMD ["node", "mcp-server/dist/server.js"]
