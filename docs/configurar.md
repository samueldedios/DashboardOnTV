# Configurar el panel

[Volver a la portada](../README.md)

En la TV, elige **Control en el celular** y apunta la cámara al código. Entra a **Configurar** con el usuario administrador. Hay tres orígenes de datos.

Home Assistant y Homepage pueden funcionar a la vez:

- Un equipo que esté en ambos, con el mismo nombre o el único de su clase en cada uno, se muestra una sola vez, con la fuente que da más datos. En **Configurar** puedes separarlo.
- Si un servidor deja de responder, el otro sigue. Los equipos repetidos se leen del que funciona y los demás conservan su último dato, en gris.

## Desde Home Assistant (recomendado)

[Home Assistant](https://www.home-assistant.io/) vigila los equipos y avisa cada cambio por una sola conexión, abierta solo mientras el panel está en pantalla. La [guía](../homeassistant/README.md) explica cómo instalarlo con Docker, qué integraciones agregar y cómo crear el token de solo lectura de la TV.

- Reconoce Proxmox (nodos, máquinas virtuales y contenedores), MikroTik, AdGuard Home, Portainer, qBittorrent, cámaras ONVIF, Ping y otras integraciones, y los sensores propios llamados `Panel <tarjeta> <medida>`.
- La tarjeta de Internet muestra la última hora de descarga y subida.
- Si Home Assistant deja de responder, quedan los últimos datos en gris, con su hora. Si ningún servidor responde y agregaste equipos en la consulta directa, se muestran esos.

Probado con Home Assistant 2026.12.4 y equipos simulados.

## Desde Homepage

Si ya usas [Homepage](https://gethomepage.dev/), escribe su dirección, por ejemplo `http://192.168.88.10:3000`. Homepage consulta los equipos y guarda sus claves; la TV solo le pide el resultado cada minuto, y solo mientras el panel está en pantalla.

- Si Homepage rechaza la dirección, agrégala a su variable `HOMEPAGE_ALLOWED_HOSTS` (por ejemplo `192.168.88.10:3000`) y reinícialo.
- Si tiene inicio de sesión con contraseña, escríbela al conectar. El acceso con OIDC no es compatible.
- De MikroTik, AdGuard Home y qBittorrent se muestran las medidas. Del resto, si están en línea, según el `siteMonitor`, `ping` o contenedor configurado en Homepage. Si solo tiene un enlace, la TV comprueba su puerto.
- Cada servicio se puede pasar a otra sección u ocultar.

Probado con Homepage 1.4.6 y 2.11.0.

## Consulta directa

La TV se conecta a cada equipo de la lista. Si también usas un servidor, estos equipos quedan de respaldo y solo se consultan cuando no responde. Cada uno se puede probar antes de guardarlo.

| Tipo | Qué muestra | Dirección |
| --- | --- | --- |
| MikroTik (RouterOS 7.1 o posterior) | Tiempo activo, CPU, memoria, clientes DHCP | `https://192.168.88.1` |
| AdGuard Home | Consultas, bloqueadas, latencia | `http://192.168.88.2:3000` |
| qBittorrent | Descarga actual | `http://192.168.88.3:8080` |
| Ping | Latencia | `1.1.1.1` |
| Puerto (NAS, NVR, cámara, FileZilla, Docker) | En línea o sin respuesta | `192.168.88.4:554` |

En MikroTik usa un usuario de solo lectura con las políticas `read` y `rest-api` (si responde "Usuario o contraseña incorrectos", agrega `api`). Con HTTPS, la app recuerda el certificado del equipo la primera vez y avisa si cambia. Las contraseñas se guardan cifradas en la TV y la web nunca las devuelve.

El panel solo consulta los equipos mientras está en pantalla.

## Cámaras

La TV muestra cuatro cámaras a la izquierda del inicio, en un solo video que arma tu servidor. Prepáralo con la sección [Cámaras](../homeassistant/README.md#4-cámaras) de la guía del servidor. Después, en **Configurar**, tarjeta **Cámaras**, escribe su dirección y la clave del video.

Con el control, elige una cámara y presiona OK para verla en toda la pantalla; Atrás vuelve. Si el video se corta, la TV lo avisa y reintenta sola. El video no tiene sonido.

Sin cámaras configuradas, ese espacio lo ocupan las tarjetas de red.

## Equipos caídos

Los equipos que no responden van siempre primero, en rojo y con el tiempo que llevan así. Si ya estaban caídos cuando la TV empezó a mirar, y el servidor no informa desde cuándo, el tiempo no aparece. OK abre el detalle de cada equipo, solo para mirar.
