# Ziti Android sample

A small application that uses the Ziti SDK for Android: a button loads the weather from [wttr.in](https://wttr.in)
through a Ziti service, with OkHttp on Ziti's socket factory and DNS resolver. It is built with the library in this
repository; an application of your own depends on `org.openziti:ziti-android` instead, as the
[main README](../README.rst) describes.

## Network

Any Ziti network will do, for example a local one from `ziti edge quickstart`. The application calls
`http://wttr.ziti/`, so it needs a service that intercepts `wttr.ziti:80` and is hosted by a router or tunneler
that can reach `wttr.in:80`, and an identity for the device that may dial it. With the `ziti` CLI, logged in to
the controller, and `router-1` replaced with the name of a router that has tunneling enabled
(`ziti edge list identities` lists routers as identities of type `Router`):

```shell
ziti edge create config wttr-intercept intercept.v1 \
    '{"protocols":["tcp"],"addresses":["wttr.ziti"],"portRanges":[{"low":80,"high":80}]}'
ziti edge create config wttr-host host.v1 '{"protocol":"tcp","address":"wttr.in","port":80}'
ziti edge create service ziti-weather-service --configs wttr-intercept,wttr-host
ziti edge create service-policy wttr-bind Bind --service-roles '@ziti-weather-service' --identity-roles '@router-1'
ziti edge create service-policy wttr-dial Dial --service-roles '@ziti-weather-service' --identity-roles '#weather'

ziti edge create identity my-phone -a weather -o my-phone.jwt
```

The file `my-phone.jwt` is the enrollment token for the device; one identity per device.

## Running

```shell
./gradlew :sample:installDebug
```

1. Copy the enrollment token to the device, for example `adb push my-phone.jwt /sdcard/Download/`.
2. Start *Ziti SampleApp*. On Android 13 and later it asks to show notifications first.
3. The *Application is not enrolled* notification, or *Enroll* in the menu, opens a file picker: pick the token.
4. Once enrolled, the button loads the weather.

The release build is minified with R8 and signed with the debug key, so `./gradlew :sample:installRelease` works too.

On an emulator with a quickstart on the same machine, start the quickstart with
`--ctrl-address localhost --router-address localhost` and forward both ports into the emulator,
`adb reverse tcp:1280 tcp:1280` and `adb reverse tcp:3022 tcp:3022`.
