// Solo para ver las caras en el PC: lo mínimo de Arduino que usa el dibujo.
#pragma once
#include <cstdint>
#include <cstring>
#include <cstddef>
#include <cstdio>
#include <cmath>
#include <algorithm>
#ifndef PI
#define PI 3.14159265358979f
#endif
using std::min; using std::max;
inline uint32_t micros() { return 0; }   // la medición del firmware (caras::prof) no sirve en el PC
