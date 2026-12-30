# Control remoto web

[Volver a la portada](../README.md)

1. Apunta la cámara al código QR que está siempre arriba a la derecha en las pantallas de DashboardOnTV. Se lee desde cerca de 1 m en una pantalla de 21 pulgadas y 2,5 m en una de 55 (calculado con una cámara simulada, sin zoom). Desde más lejos, usa el zoom del celular o ábrelo en grande con OK. Sin cámara, el QR grande muestra la dirección y el PIN.
   Para no escanear otra vez, agrega la página a la pantalla de inicio del celular. Conviene reservar la IP de la TV en el router: si cambia, el acceso directo deja de abrir. En algunos celulares el acceso directo pide el PIN la primera vez.
2. Pulsa "Mostrar código en la TV" y escribe el código de seis caracteres. Solo se hace una vez.

Las teclas pasan por el servicio de control remoto de Google que traen los equipos con Google TV y Android TV. En los TV box sin ese servicio solo funcionan el volumen y, con la captura de Inicio activa, Inicio y Atrás. Desde Android 13 también funcionan las flechas y OK.

## Quién puede hacer qué

El QR y el PIN solo dan el control remoto y la lista de apps. Cualquiera que vea la TV y esté en tu red puede usarlos. Cambiar la configuración exige el usuario y la contraseña del administrador. En **Acceso y encendido** se cambian y se crea otro PIN, que saca a los demás celulares.

Si olvidas la contraseña, `adb shell pm clear com.samueldedios.dashboardontv` borra toda la configuración y vuelve a mostrar el asistente.

## Encender la TV

- **Desde su propia web:** solo si la TV mantiene la red y la app activas en reposo. Depende del modelo. La opción "Responder con la TV en reposo" lo favorece y gasta algo más de energía.
- **Desde otra TV con la app:** agrega la primera en **Otras pantallas** con su dirección MAC. Se enciende por Wake on LAN si el modelo lo admite y lo tiene activado.
- **Si está apagada del todo o desenchufada,** la web no puede encenderla.

Los números, colores, guía y grabación funcionan según lo que admita cada TV o app.

La web usa HTTP dentro de la red local. No abras su puerto a Internet.
