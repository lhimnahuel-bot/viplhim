# VIPLHIM v4 — Comunicación Privada Sin Internet

Proyecto Android completo, depurado y listo para compilar y publicar con enlace directo de descarga e invitación.

## Novedades y correcciones respecto a v3
- **Proyecto compilable completo**: reconstruidos `MeshPacket.kt`, `Transport.kt`, `NearbyTransport.kt`, `AudioEngine.kt`, `VolumeKeyService.kt`, `settings.gradle.kts`, `build.gradle.kts` y recursos XML.
- **Corrección de malla y BLE**: `MeshPacket` excluye el `TTL` mutable del MAC/AAD para que los repetidores ciegos funcionen; `BleTransport` incluye fragmentación/reensamblado para MTU pequeños y guardas contra `SecurityException`.
- **Anti-repetición persistente**: `ReplayWindow` guarda las épocas vistas en `SecureStore` para resistir reinicios.
- **Funciones masivas**:
  - **1 toque**: plantilla `Grupo privado rápido`, `Barrio / Vecinos` y `Viaje / Ruta`.
  - **Multi-grupo**: podés pertenecer a varios grupos/redes y cambiar entre ellos sin perder claves.
  - **Canales personalizados**: el administrador puede agregar canales nuevos.
  - **GPS en alertas urgentes** (offline vía satélite) con botón para abrir mapa.
  - **Huella de seguridad** (números tipo Signal) e historial de mensajes cifrado.
  - **Modo ahorro de batería** para BLE.
- **Servidor relé + web sin dependencias (`server/server.js`)**: corre con Node.js 18+ sin `npm install`.

## Cómo generar el APK y obtener el enlace público gratis en 2 minutos
1. Subí esta carpeta a un repositorio en GitHub (puede ser privado o público) y habilitá **Settings → Pages → Source: GitHub Actions**.
2. El workflow `.github/workflows/build-and-publish.yml` compila el APK firmado, lo publica en **Releases** y despliega `web/` en `https://<tu-usuario>.github.io/<repo>/j/`.
3. Cada persona que reciba el enlace por WhatsApp descarga el APK, lo instala y entra a su grupo privado con su propia identidad.

## Cómo levantar el servidor relé opcional (para conectar sitios a distancia)
```bash
ROOMS='{"ROOM_HEX":"KEY_HEX"}' PORT=8080 node server/server.js
```
Para uso en internet poné delante Caddy o nginx con TLS (`wss://` y `https://`).
