# Build context = ./web (xem docker-compose.yml)
FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json* ./
RUN if [ -f package-lock.json ]; then npm ci; else npm install; fi
COPY . .
RUN npm run build

FROM nginx:1.27-alpine
# nginx.conf là template: entrypoint của image chạy envsubst vào /etc/nginx/conf.d/default.conf lúc khởi động.
# Chỉ thay các biến liệt kê trong NGINX_ENVSUBST_FILTER để không đụng biến nội bộ của nginx ($host, $uri...).
COPY nginx.conf /etc/nginx/templates/default.conf.template
COPY --from=build /app/dist /usr/share/nginx/html
ENV PORT=80 \
    API_UPSTREAM=http://backend:8080 \
    NGINX_RESOLVER=127.0.0.11 \
    NGINX_ENVSUBST_FILTER="^(PORT|API_UPSTREAM|NGINX_RESOLVER)$"
EXPOSE 80
