FROM node:20-alpine AS build
WORKDIR /app
ARG VITE_AMAP_JS_KEY=""
ARG VITE_AMAP_SECURITY_CODE=""
ENV VITE_AMAP_JS_KEY=$VITE_AMAP_JS_KEY
ENV VITE_AMAP_SECURITY_CODE=$VITE_AMAP_SECURITY_CODE
COPY frontend/package*.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ .
RUN npm run build

FROM nginx:1.25-alpine
COPY --from=build /app/dist /usr/share/nginx/html
COPY deploy/nginx.container.conf /etc/nginx/conf.d/default.conf
EXPOSE 80
