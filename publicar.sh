#!/usr/bin/env bash
set -e

echo "=== VIPLHIM - Publicador Automático ==="
if ! command -v git >/dev/null 2>&1; then
  echo "Instalando/verificando git requerido."
  exit 1
fi

if [ ! -d ".git" ]; then
  git init -b main
fi

if ! git remote get-url origin >/dev/null 2>&1; then
  read -p "Pegá la URL de tu repositorio de GitHub (ej. https://github.com/usuario/viplhim.git): " REPO_URL
  git remote add origin "$REPO_URL"
fi

git add -A
git commit -m "Publicar VIPLHIM v4 automático" || true
git branch -M main
git push -u origin main

ORIGIN=$(git remote get-url origin | sed 's/\.git$//')
USER=$(echo "$ORIGIN" | awk -F'/' '{print $(NF-1)}')
REPO=$(echo "$ORIGIN" | awk -F'/' '{print $NF}')

echo ""
echo "¡Listo! GitHub Actions está compilando tu APK ahora."
echo "Activá Settings -> Pages -> Source: GitHub Actions (solo la primera vez)."
echo "Tu enlace para pasar por WhatsApp será:"
echo "https://${USER}.github.io/${REPO}/j/"
