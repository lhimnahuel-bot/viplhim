# VIPLHIM

VIPLHIM es una app Android de voz tipo pulsar-para-hablar, mensajes breves y alertas para grupos privados. Entre teléfonos cercanos puede comunicarse por Bluetooth y conexiones cercanas sin depender de datos móviles. Un relé propio con TLS permite conectar sitios lejanos usando internet.

## Mensaje breve para WhatsApp

> ¿Se corta la señal en tu trabajo, comercio o viaje? Con VIPLHIM podés hablar y mandar mensajes breves y alertas con tu equipo cuando los teléfonos están cerca, sin datos móviles. Para cuadrillas, comercios, viajes y familia. Descargá la app para Android y armá tu grupo privado: [tu enlace]

La página `web/j/` incluye la descarga, el botón de WhatsApp y una imagen de vista previa. El workflow completa la URL pública al publicar en GitHub Pages.

## Compilar

Se necesita Java 17 y Android SDK 34. El wrapper de Gradle 8.7 está incluido:

```powershell
.\gradlew.bat assembleDebug
```

En esta computadora, Java, Gradle y Android SDK quedaron instalados para reutilizarse en `C:\Users\PC\Documents\Codex\toolchains\android-viplhim`. El APK de depuración se genera en `app/build/outputs/apk/debug/app-debug.apk`; sirve para pruebas. El paquete de producción se firma con una clave persistente.

## Publicar la descarga

1. Subí este proyecto a un repositorio de GitHub y activá GitHub Pages con GitHub Actions como fuente.
2. Configurá los secretos `VIPLHIM_KEYSTORE_B64`, `VIPLHIM_KEYSTORE_PASS`, `VIPLHIM_KEY_ALIAS` y `VIPLHIM_KEY_PASS` con tu clave de firma persistente.
3. Ejecutá el workflow. Publica el APK firmado en Releases y despliega la página y su vista previa para WhatsApp. Si usás un dominio propio, agregá la variable de repositorio `VIPLHIM_INVITE_BASE` con la URL pública base.

Guardá una copia segura de la clave y sus contraseñas. Todas las actualizaciones deben usar esa misma clave. El workflow se detiene si faltan secretos y no usa contraseñas públicas o claves efímeras.

## Relé opcional

```bash
ROOMS='{"ROOM_HEX":"KEY_HEX"}' PORT=8080 node server/server.js
```

Poné Caddy o nginx con TLS delante del servidor y configurá el canal en la app con una dirección `wss://`. El servidor retransmite paquetes autenticados y cifrados. No expongas su listener HTTP sin TLS a internet.

## Permisos y alcance

La voz requiere micrófono; la red cercana requiere permisos de Bluetooth. La ubicación es opcional y solo se agrega a una alerta urgente si la habilitás y hay una posición reciente. El alcance de la red directa depende de los dispositivos y el entorno. Para sitios lejanos hace falta configurar un relé con internet. Probá la app en los teléfonos del equipo antes de depender de ella en una emergencia.
