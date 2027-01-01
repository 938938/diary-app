// Mac에서 테스트를 돌릴 때만 쓴다. 앱에는 들어가지 않는다.
// Robolectric이 부르는 Apple의 tmpfile()은 잠깐 프로세스의 모든 스레드에서 신호를 막는다. 두 스레드가 동시에 부르면
// 막힌 채로 남아 JVM이 CPU를 100% 쓰며 영원히 멈춘다. 신호를 건드리지 않는 것으로 바꿔 끼운다.
// https://github.com/robolectric/robolectric/issues/11966 이 고쳐진 버전으로 올리면 지운다.
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

static FILE *safe_tmpfile(void) {
    const char *dir = getenv("TMPDIR");
    char path[PATH_MAX];
    snprintf(path, sizeof path, "%s/diary-test.XXXXXX", dir && *dir ? dir : "/tmp");
    int fd = mkstemp(path);
    if (fd < 0) return NULL;
    unlink(path);
    FILE *file = fdopen(fd, "w+");
    if (!file) close(fd);
    return file;
}

__attribute__((used, section("__DATA,__interpose")))
static const struct { const void *new_function, *old_function; } interpose = { safe_tmpfile, tmpfile };
