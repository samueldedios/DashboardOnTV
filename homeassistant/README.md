# Home Assistant para DashboardOnTV

Home Assistant vigila los equipos y la TV solo muestra lo que recibe. Esta guía lo instala en una máquina virtual de Proxmox y lo conecta con la app. Las direcciones son de ejemplo: cámbialas por las tuyas.

## 1. Crear la máquina virtual

Necesita 2 núcleos, 2 GB de RAM (4 GB si agregas cámaras o complementos) y 32 GB de disco. En la consola del nodo de Proxmox, con un número de máquina libre (`110`) y tu almacenamiento (`local-lvm`):

```shell
VM=110; DISCO=local-lvm; V=18.4
cd /var/tmp
wget https://github.com/home-assistant/operating-system/releases/download/$V/haos_ova-$V.qcow2.xz
unxz haos_ova-$V.qcow2.xz
qm create $VM --name home-assistant --memory 2048 --cores 2 --cpu host --machine q35 --ostype l26 \
  --bios ovmf --efidisk0 $DISCO:0,efitype=4m,pre-enrolled-keys=0 \
  --scsihw virtio-scsi-single --net0 virtio,bridge=vmbr0 --agent enabled=1 --onboot 1
qm set $VM --scsi0 $DISCO:0,import-from=/var/tmp/haos_ova-$V.qcow2,discard=on
qm set $VM --boot order=scsi0
qm start $VM
```

La versión vigente está en las [publicaciones de Home Assistant OS](https://github.com/home-assistant/operating-system/releases). Si la máquina termina en "UEFI Shell", desactiva Secure Boot en su BIOS.

Reserva una dirección fija para la máquina en el DHCP del router. A los pocos minutos abre `http://DIRECCIÓN:8123` y crea tu usuario. Usa la versión 2026.12.2 o posterior: las anteriores tienen una falla de seguridad crítica.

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

Ninguna integración ofrece estos datos; los agrega [dashboardontv.yaml](dashboardontv.yaml).

1. En el MikroTik (RouterOS 7.1 o posterior) activa el servicio `www-ssl` con un certificado. Si usas `www`, escribe las direcciones con `http://`, y la clave viajará sin cifrar.
2. En el NAS activa SNMP v2c en Servicios > SNMP y elige una comunidad.
3. Instala el complemento File editor. Copia `dashboardontv.yaml` a `/config`, y las líneas de [secrets.ejemplo.yaml](secrets.ejemplo.yaml) a `/config/secrets.yaml` con tus datos.
4. En `configuration.yaml` agrega:

   ```yaml
   homeassistant:
     packages:
       dashboardontv: !include dashboardontv.yaml
   ```

5. En Herramientas para desarrolladores, verifica la configuración y reinicia.

Si tu proveedor no entra por `ether1`, cámbialo en el archivo. Si no tienes un Asustor, borra las partes `sensor` y `template`. Si el NAS no muestra datos, comprueba qué responde:

```shell
snmpwalk -v2c -c COMUNIDAD DIRECCIÓN_DEL_NAS 1.3.6.1.4.1.44738
```

Para agregar una tarjeta propia, crea sensores con el nombre `Panel <tarjeta> <medida>`, por ejemplo "Panel UPS estado". Medidas: cpu, memoria, disco, temperatura, descarga, subida, latencia, activo y estado.

## 4. Conectar la TV

1. En **Ajustes > Personas > Usuarios** agrega un usuario `tv`, sin marcar Administrador y con "Sólo acceso local".
2. Déjalo en solo lectura, para que nadie controle la casa con ese token. Home Assistant no lo ofrece en pantalla: con tu usuario administrador abierto, presiona F12 y pega en la consola del navegador:

   ```js
   (async h=>{const u=(await h.callWS({type:'config/auth/list'})).find(u=>u.username=='tv');return (await h.callWS({type:'config/auth/update',user_id:u.id,group_ids:['system-read-only']})).user.group_ids})(document.querySelector('home-assistant').hass)
   ```

   Debe responder `['system-read-only']`.
3. Entra con el usuario `tv` en una ventana privada. En su perfil, pestaña Seguridad, crea un token de acceso de larga duración.
4. En la web de DashboardOnTV entra a **Configurar**, elige Home Assistant y escribe la dirección y el token.

La app reparte los equipos en "Red local" y "Equipos y servicios". Los almacenamientos de Proxmox, cada contenedor de Portainer y los equipos de otras integraciones empiezan ocultos; se muestran desde esa misma página.
