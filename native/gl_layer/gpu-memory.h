#ifndef FACTORIO_ANDROID_GPU_MEMORY_H
#define FACTORIO_ANDROID_GPU_MEMORY_H

#define MAX_LEVELS 16

static int level_size(int size, int level) { return size >> level ? size >> level : 1; }

static int cube_face(unsigned target) {
    const unsigned face = target - GL_TEXTURE_CUBE_MAP_POSITIVE_X;
    return face < 6 ? (int)face : -1;
}

static unsigned texture_target(unsigned target) { return cube_face(target) >= 0 ? GL_TEXTURE_CUBE_MAP : target; }

#endif /* FACTORIO_ANDROID_GPU_MEMORY_H */
