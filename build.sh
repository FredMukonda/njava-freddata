#!/bin/sh
# Builds jar/freddata.jar from src/. NJava must be in a folder NJava next to this one, or set NJAVA to it.
cd "$(dirname "$0")"
NJAVA="${NJAVA:-../NJava}"
[ -f "$NJAVA/lib/njava.jar" ] || NJAVA=../../NJava
CP=$(ls "$NJAVA"/lib/*.jar | tr '\n' ':')
java -cp "$CP" -Dnjava.home="$NJAVA" njava.Pkg build .
