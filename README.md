# OpenSight

OpenSight is a free, open source Android assistant for blind and low vision people. It describes what the camera sees, guides the user toward objects and faces with spoken directions and vibration, recognizes saved faces on the device, and lets volunteers collect training photos.

All recognition runs on the phone. No account and no paid service is needed.

## Features

Object detection with distance and direction, face mode with face count, distance and guidance until the face is centered, on-device face recognition with saved names, photo collection mode for building better street datasets.

## Building

Requirements: JDK 21, Android SDK platform 36. Run `./gradlew assembleDebug`. The detection models are downloaded during the first build.

Release signing reads `keystore.properties` in the project root (storeFile, storePassword, keyAlias, keyPassword). The optional photo collection upload reads its key from `app/opensight_upload_key.txt` and sends photos to the project server. Neither file is part of this repository.

The `ops` folder holds the scripts used to build on a server and run builds from a phone through Termux, plus the server that stores collected photos.

## License

GNU Affero General Public License v3.0.

The detection model weights are trained partly on the India Driving Dataset (https://idd.insaan.iiit.ac.in) and are for non-commercial use only. See MODEL_LICENSE.md.
