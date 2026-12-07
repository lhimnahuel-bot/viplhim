# VIPLHIM

VIPLHIM es una app Android de voz tipo pulsar-para-hablar, mensajes breves y alertas para grupos privados. Entre teléfonos compatibles prioriza Wi‑Fi Aware para conectar equipos directamente y retransmitir paquetes cifrados sin internet. Nearby queda como compatibilidad; Bluetooth LE se puede activar como respaldo opcional. Un relé propio con TLS permite conectar sitios lejanos usando internet.

## Mensaje breve para WhatsApp

> ¿Se corta la señal en tu trabajo, comercio o viaje? Con VIPLHIM podés hablar y mandar mensajes breves y alertas con tu equipo cuando los teléfonos están cerca, sin datos móviles. Para cuadrillas, comercios, viajes y familia. Descargá la app para Android y armá tu grupo privado: [tu enlace]

La página `web/j/` incluye la descarga, el botón de WhatsApp y una imagen de vista previa. El workflow completa la URL pública al publicar en GitHub Pages.

## Usar VIPLHIM en Windows

Desde Windows, abrí `web/pc/` en Microsoft Edge o Chrome. Una vez publicado, se podrá instalar como aplicación web (PWA). Permite mensajes breves cifrados a través de una centralita WSS configurada en el canal; la invitación se procesa en el navegador y la clave no se guarda. Usá HTTPS y compartí la invitación solo con integrantes autorizados. No ofrece voz PTT ni Bluetooth desde el navegador; esas funciones requieren la app Android.

## Verificación de integración

`web/simulator/ejecutar-verificacion.bat` inicia una comprobación local del relé real con 4 salas y 40 clientes WebSocket virtuales (10 por sala), valida cifrado, aislamiento, repetición, paquetes duplicados/manipulados y el límite de conexiones; luego abre el informe en `web/simulator/index.html`. También puede ejecutarse desde la raíz con `node server/simulate-real.js`. Usa claves aleatorias temporales y enlaza el relé a `127.0.0.1`.

Esta prueba valida el software de relay y el formato de paquetes, no las radios ni dispositivos Android/Windows reales. La app incluye Wi‑Fi Aware directo y repetición de paquetes, pero el alcance físico y la compatibilidad se deben comprobar con teléfonos que admitan Wi‑Fi Aware.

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

## Centralita privada opcional

Cada celular de la malla puede retransmitir paquetes cifrados; el teléfono administrador ya participa como nodo. La centralita dedicada agrega una red Wi‑Fi propia y un punto de relé persistente. VIPLHIM no configura el hotspot ni reemplaza el equipo físico.

1. En la app, el administrador abre **Centralita propia (opcional) · configurar canal**.
2. Copia `ROOM` y `KEY` al archivo local `server/.env` del equipo. No subas ese archivo al repositorio.
3. Inicia el relé con Docker Compose y coloca Caddy en el equipo para ofrecer `wss://` con un certificado válido.
4. En la app guarda el nombre WSS del relé en el canal. Al invitar nuevos integrantes, usa invitaciones generadas después de configurar la centralita.

Para una red solo local, el router debe resolver el nombre del certificado al equipo central (DNS interno/split DNS). Android debe poder validar el certificado con sus autoridades de confianza. No se habilita `ws://` ni tráfico de texto claro.

Ejemplo en un equipo Linux con Docker Compose y Caddy instalados:

```bash
cp server/.env.example server/.env
# Editá server/.env y reemplazá ROOM_HEX y KEY_HEX con los datos de la app.
docker compose -f server/docker-compose.yml --env-file server/.env up -d --build
```

Caddyfile de ejemplo: `server/Caddyfile.example`. El puerto interno del relé queda enlazado a `127.0.0.1`; solo Caddy expone HTTPS/WSS. El relé autentica cada sala y reenvía paquetes cifrados, sin tener la clave de contenido.

## Administración y revocación

El panel del operador muestra enlaces disponibles/activos por transporte y permite abrir huellas, invitar por puesto y rotar claves. La versión actual usa secretos por grupo/canal compartidos: para expulsar con garantía a alguien que conserva una invitación hay que rotar la clave correspondiente y volver a invitar a quienes siguen. La baja individual inmediata requiere una futura lista de membresía firmada y claves por usuario; el panel no la presenta como disponible.

## Permisos y alcance

La voz requiere micrófono; Wi‑Fi Aware requiere Wi‑Fi activo y soporte del equipo. La app también necesita permisos de dispositivos cercanos. Bluetooth LE solo se activa si elegís el respaldo opcional. La ubicación es opcional y solo se agrega a una alerta urgente si la habilitás y hay una posición reciente. El alcance de la red directa depende de los dispositivos y el entorno. Para sitios lejanos hace falta configurar un relé con internet. Probá la app en los teléfonos del equipo antes de depender de ella en una emergencia.
