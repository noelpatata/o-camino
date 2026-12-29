# O Camiño

Los buses urbanos de Santiago de Compostela, fácil: dices a dónde vas y te dice qué bus coger, cuándo pasa y dónde bajarte.

**[Descargar para Android](https://github.com/noelpatata/o-camino/releases/latest)** (Android 11 o superior)

<p>
<img src="docs/inicio.png" width="240" alt="Pantalla de inicio con mis rutas y las paradas cercanas">
<img src="docs/ruta.png" width="240" alt="Cómo llegar al Hospital Clínico">
<img src="docs/mapa.png" width="240" alt="Mapa con todos los buses en vivo">
</p>

- **¿A dónde vas?** Una calle, un edificio, la estación. Sale el bus, la parada y los minutos en vivo.
- **Mis rutas.** Guarda las que haces siempre y las tienes en la pantalla de inicio. Si estás en el otro extremo, se dan la vuelta solas.
- **Cerca de ti.** Las paradas que tienes al lado y cuánto falta para cada bus.
- **Mapa en vivo.** Todos los buses de la ciudad, por GPS.
- Sin cuenta, sin anuncios y sin rastreadores.

## Instalar

Descarga el `.apk` de la última versión y ábrelo. Android te pedirá permiso para instalar apps desde el navegador: es normal en las que no vienen de Google Play.

## Privacidad

Tus rutas y favoritas se guardan en el móvil, no hay ningún servidor propio. Para calcular una ruta, la app manda a bus.stela.gal el origen y el destino; si sales de donde estás, tu ubicación va redondeada a unos 100 m. Los mapas se descargan de OpenStreetMap.

## Compilar

`./gradlew :app:assembleDebug`, y las pruebas con `./gradlew :app:testDebugUnitTest`. `tools/make_network.py` actualiza las líneas y paradas que van dentro de la app.

---

App no oficial, sin relación con Stela Bus, Monbus ni el Concello de Santiago. Los datos son los que publica [bus.stela.gal](https://bus.stela.gal); si cambian su web, puede dejar de funcionar. Mapas © colaboradores de [OpenStreetMap](https://www.openstreetmap.org/copyright).
