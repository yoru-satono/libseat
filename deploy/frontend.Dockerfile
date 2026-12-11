FROM node:24.18.0-alpine AS build
WORKDIR /app
RUN corepack enable
COPY --from=vue-source package.json pnpm-lock.yaml pnpm-workspace.yaml ./
RUN pnpm install --frozen-lockfile
COPY --from=vue-source index.html env.d.ts tsconfig.json tsconfig.app.json tsconfig.node.json vite.config.ts ./
COPY --from=vue-source public/ public/
COPY --from=vue-source src/ src/
ENV VITE_API_BASE_URL=/api/v1
RUN pnpm run build-only

FROM nginx:1.29.5-alpine
COPY --from=build /app/dist/ /usr/share/nginx/html/
COPY deploy/nginx.conf /etc/nginx/conf.d/default.conf
