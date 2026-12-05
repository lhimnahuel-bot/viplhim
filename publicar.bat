@echo off
setlocal
echo === VIPLHIM - Publicador Automatico (Windows) ===

where git >nul 2>&1
if errorlevel 1 (
  echo Error: Git no esta instalado. Descargalo desde https://git-scm.com
  pause
  exit /b 1
)

if not exist ".git" (
  git init -b main
)

git remote get-url origin >nul 2>&1
if errorlevel 1 (
  set /p REPO_URL="Pega la URL de tu repositorio de GitHub (ej. https://github.com/usuario/viplhim.git): "
  git remote add origin "%REPO_URL%"
)

git add -A
git commit -m "Publicar VIPLHIM v4 automatico"
git branch -M main
git push -u origin main

echo.
echo Listo! GitHub Actions esta compilando tu APK ahora.
echo Activa Settings - Pages - Source: GitHub Actions (solo la primera vez).
echo Tu enlace para pasar por WhatsApp sera:
echo https://TU-USUARIO.github.io/TU-REPO/j/
pause
