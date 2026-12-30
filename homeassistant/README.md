# Servidor de DashboardOnTV

Home Assistant vigila los equipos y la TV solo muestra lo que recibe. Un segundo contenedor une cuatro cámaras en un solo video. Las direcciones son de ejemplo: cámbialas por las tuyas.

## 1. Iniciar Home Assistant

Si ya tienes Home Assistant en Docker, no lo instales de nuevo: ejecuta solo las tres primeras líneas y usa su carpeta de configuración donde la guía dice `~/servidor/config`.

Para empezar de cero necesitas una máquina virtual con Linux, [Docker Engine](https://docs.docker.com/engine/install/) y su complemento Compose. Para Home Assistant solo bastan 2 núcleos y 2 GB de RAM; con las cámaras, prevé 4 GB.

```shell
git clone -b develop https://github.com/samueldedios/DashboardOnTV.git
cp -r DashboardOnTV/homeassistant ~/servidor && cd ~/servidor
cp ejemplo.env .env && chmod 600 .env
docker compose up -d
```

Reserva una dirección fija para la máquina en el DHCP del router. A los pocos minutos abre `http://DIRECCIÓN:8123` y crea tu usuario. Los archivos de Home Assistant quedan en `~/servidor/config`.

Para actualizar, cambia la versión en `compose.yaml` y ejecuta `docker compose pull && docker compose up -d`. No uses una versión anterior a la 2026.12.2: tienen una falla de seguridad crítica.

## 2. Agregar los equipos

En **Ajustes > Dispositivos y servicios > Añadir integración**:

| Equipo | Integración | Antes hay que crear |
| --- | --- | --- |
| Proxmox | Proxmox VE | Un usuario con el rol `PVEAuditor` y un token (abajo) |
| MikroTik | Mikrotik | Un usuario de solo lectura (abajo). Puerto 8728 |
| AdGuard Home | AdGuard Home | Nada: usa tu usuario |
| Docker | Portainer | Un token en Portainer: My account > Access tokens |
| qBittorrent | qBittorrent | Nada: usa tu usuario |
| NVR, DVR y cámaras | ONVIF | Un usuario ONVIF en el equipo. Créalo primero: varios intentos fallidos pueden bloquear a Home Assistant por unos 30 minutos |
| Cualquier otro | Ping (ICMP) | Nada. Cambia el nombre del dispositivo para que la TV muestre "FileZilla" y no una dirección |

Usuario y token en la consola de Proxmox:

```shell
pveum user add homeassistant@pve
pveum acl modify / --users homeassistant@pve --roles PVEAuditor
pveum user token add homeassistant@pve ha --privsep 0
```

El último comando muestra el secreto una sola vez. En Home Assistant marca "usar token", con usuario `homeassistant`, reino `pve` e identificador `ha`.

Usuario en la terminal del MikroTik:

```shell
/user group add name=panel policy=read,api,rest-api,test
/user add name=panel group=panel password=CAMBIAR address=DIRECCIÓN_DE_HOME_ASSISTANT
```

## 3. Tráfico de Internet y NAS Asustor

Ninguna integración ofrece estos datos; los agrega `config/dashboardontv.yaml`.

1. En el MikroTik (RouterOS 7.1 o posterior) activa el servicio `www-ssl` con un certificado. Si usas `www`, escribe las direcciones con `http://`, y la clave viajará sin cifrar.
2. En el NAS activa SNMP v2c en Servicios > SNMP y elige una comunidad.
3. Escribe tus datos en `secrets.yaml` y revisa que `ether1` sea el puerto de tu proveedor en `dashboardontv.yaml`:

   ```shell
   cd ~/servidor/config
   grep -v '^#' secrets.ejemplo.yaml | sudo tee -a secrets.yaml
   sudo nano secrets.yaml
   ```

4. Agrega los sensores a la configuración, compruébala y reinicia:

   ```shell
   printf '\nhomeassistant:\n  packages:\n    dashboardontv: !include dashboardontv.yaml\n' | sudo tee -a configuration.yaml
   docker exec homeassistant python -m homeassistant --script check_config -c /config
   docker restart homeassistant
   ```

   Si `configuration.yaml` ya tenía una línea `homeassistant:`, pon `packages:` debajo de ella en lugar de repetirla.

Si no tienes un Asustor, borra las partes `sensor` y `template`. Si el NAS no muestra datos, comprueba qué responde:

```shell
snmpwalk -v2c -c COMUNIDAD DIRECCIÓN_DEL_NAS 1.3.6.1.4.1.44738
```

Para agregar una tarjeta propia, crea sensores con el nombre `Panel <tarjeta> <medida>`, por ejemplo "Panel UPS estado". Medidas: cpu, memoria, disco, temperatura, descarga, subida, latencia, activo y estado.

## 4. Cámaras

La TV recibe un solo video con cuatro cuadros, así cualquier TV box puede con él. Cada cuadro acepta cualquier dirección RTSP: puedes mezclar canales del grabador y cámaras sueltas.

1. Escribe en `.env` la clave del video, y la dirección y el nombre de cada cámara. Los formatos de Dahua e Imou están en el archivo. Crea en el grabador un usuario que solo pueda ver.
2. Prueba cada dirección una vez en VLC antes de seguir. Si la clave es incorrecta, el servidor insistirá y el grabador puede bloquearlo por unos 30 minutos.
3. Inicia el contenedor:

   ```shell
   cd ~/servidor
   docker compose up -d camaras
   ```

4. Abre el resultado en VLC: `rtsp://tv:CLAVE@DIRECCIÓN:8554/mosaico`.

Si una cámara se cae, su cuadro dice "Sin señal", las demás siguen y vuelve sola. El video se arma solo mientras alguien lo mira. No abras el puerto 8554 a Internet.

## 5. Conectar la TV

1. En **Ajustes > Personas > Usuarios** agrega un usuario `tv`, sin marcar Administrador y con "Sólo acceso local".
2. Déjalo en solo lectura, para que nadie controle la casa con ese token. Home Assistant no lo ofrece en pantalla: con tu usuario administrador abierto, presiona F12 y pega en la consola del navegador:

   ```js
   (async h=>{const u=(await h.callWS({type:'config/auth/list'})).find(u=>u.username=='tv');return (await h.callWS({type:'config/auth/update',user_id:u.id,group_ids:['system-read-only']})).user.group_ids})(document.querySelector('home-assistant').hass)
   ```

   Debe responder `['system-read-only']`.
3. Entra con el usuario `tv` en una ventana privada. En su perfil, pestaña Seguridad, crea un token de acceso de larga duración.
4. En la web de DashboardOnTV entra a **Configurar**, elige Home Assistant y escribe la dirección y el token.

La app reparte los equipos en "Red local" y "Equipos y servicios". Los almacenamientos de Proxmox, cada contenedor de Portainer y los equipos de otras integraciones empiezan ocultos; se muestran desde esa misma página.
