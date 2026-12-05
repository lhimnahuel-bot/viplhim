FROM node:18-alpine
WORKDIR /app
COPY server/server.js ./server/server.js
COPY web ./web
ENV PORT=8080
EXPOSE 8080
CMD ["node", "server/server.js"]
