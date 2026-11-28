#include <jni.h>
#include <stdlib.h>
#include <unistd.h>
#include <fcntl.h>
#include <pty.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <string.h>

JNIEXPORT jintArray JNICALL
Java_com_nightshade_term_MainActivity_createSubprocess(
        JNIEnv *env,
        jobject thiz,
        jstring cmd,
        jstring homeDir,
        jstring prefixDir) {

    const char *cmdStr = (*env)->GetStringUTFChars(env, cmd, 0);
    const char *homeStr = (*env)->GetStringUTFChars(env, homeDir, 0);
    const char *prefixStr = (*env)->GetStringUTFChars(env, prefixDir, 0);

    int masterFd;
    struct winsize ws = {24, 80, 0, 0};
    pid_t pid = forkpty(&masterFd, NULL, NULL, &ws);

    if (pid == 0) {
        setenv("HOME", homeStr, 1);
        setenv("PREFIX", prefixStr, 1);
        setenv("TMPDIR", homeStr, 1);
        setenv("TERM", "xterm-256color", 1);

        char pathEnv[1024];
        snprintf(
            pathEnv,
            sizeof(pathEnv),
            "%s/bin:%s/local/bin:%s/opt/jdk/bin:/system/bin:/system/xbin",
            prefixStr, prefixStr, prefixStr
        );
        setenv("PATH", pathEnv, 1);

        char ldEnv[1024];
        snprintf(ldEnv, sizeof(ldEnv), "%s/lib:%s/lib64", prefixStr, prefixStr);
        setenv("LD_LIBRARY_PATH", ldEnv, 1);

        char classPathEnv[1024];
        snprintf(classPathEnv, sizeof(classPathEnv), ".:%s/share/java/*", prefixStr);
        setenv("CLASSPATH", classPathEnv, 1);

        char nodePathEnv[1024];
        snprintf(nodePathEnv, sizeof(nodePathEnv), "%s/lib/node_modules", prefixStr);
        setenv("NODE_PATH", nodePathEnv, 1);

        chdir(homeStr);
        execl(cmdStr, cmdStr, "-", (char *) NULL);
        _exit(127);
    }

    (*env)->ReleaseStringUTFChars(env, cmd, cmdStr);
    (*env)->ReleaseStringUTFChars(env, homeDir, homeStr);
    (*env)->ReleaseStringUTFChars(env, prefixDir, prefixStr);

    jintArray result = (*env)->NewIntArray(env, 2);
    jint fill[2] = {masterFd, pid};
    (*env)->SetIntArrayRegion(env, result, 0, 2, fill);
    return result;
}
