# Build context = ./web (xem docker-compose.yml)
FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json* ./
RUN if [ -f package-lock.json ]; then npm ci; else npm install; fi
COPY . .
RUN npm run build

# nginx-unprivileged: chạy bằng user nginx (uid 101), không cần quyền root hay capability nào.
# PoRender chạy container với CapDrop ALL + no-new-privileges; image nginx chính thức sẽ chết vì chown
# /var/cache/nginx khi khởi động. Bản unprivileged để pid và thư mục tạm trong /tmp.
FROM nginxinc/nginx-unprivileged:1.27-alpine
# nginx.conf là template: entrypoint của image chạy envsubst vào /etc/nginx/conf.d/default.conf lúc khởi động.
# Chỉ thay các biến liệt kê trong NGINX_ENVSUBST_FILTER để không đụng biến nội bộ của nginx ($host, $uri...).
COPY nginx.conf /etc/nginx/templates/default.conf.template
COPY --from=build /app/dist /usr/share/nginx/html
ENV PORT=8080 \
    API_UPSTREAM=http://backend:8080 \
    NGINX_RESOLVER=127.0.0.11 \
    NGINX_ENVSUBST_FILTER="^(PORT|API_UPSTREAM|NGINX_RESOLVER)$"
EXPOSE 8080
