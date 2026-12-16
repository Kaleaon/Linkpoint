#ifndef OPJ_CONFIG_PRIVATE_H_INCLUDED
#define OPJ_CONFIG_PRIVATE_H_INCLUDED

/* OpenJPEG 2.5.3 vendored private configuration for Android NDK & POSIX hosts. */
#define OPJ_PACKAGE_VERSION "2.5.3"

#define _LARGEFILE_SOURCE
#define _FILE_OFFSET_BITS 64
#define OPJ_HAVE_FSEEKO 1

#if defined(__linux__) || defined(__ANDROID__)
#define OPJ_HAVE_MALLOC_H 1
#endif

#if defined(__unix__) || defined(__APPLE__) || defined(__ANDROID__)
#define OPJ_HAVE_POSIX_MEMALIGN 1
#endif

#if defined(_WIN32)
#define OPJ_HAVE__ALIGNED_MALLOC 1
#endif

#if !defined(_POSIX_C_SOURCE) && !defined(_WIN32)
#if defined(OPJ_HAVE_FSEEKO) || defined(OPJ_HAVE_POSIX_MEMALIGN)
#define _POSIX_C_SOURCE 200112L
#endif
#endif

#if defined(__BYTE_ORDER__) && defined(__ORDER_BIG_ENDIAN__)
#if __BYTE_ORDER__ == __ORDER_BIG_ENDIAN__
#define OPJ_BIG_ENDIAN 1
#endif
#elif defined(__BIG_ENDIAN__)
#define OPJ_BIG_ENDIAN 1
#endif

#endif
