/*
 * Copyright 2026-2027 XiaoTong6666
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#include <jni.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <time.h>
#include <cerrno>
extern "C" long meowscope_fixture_gateway(long,long,long,long,long);
extern "C" JNIEXPORT jlong JNICALL
Java_io_github_xiaotong6666_meowscope_secondary_SyscallProbe_burstNative(JNIEnv*,jclass) {
    long pid=getpid(), count=0;
    for(int i=0;i<5000;i++) if(meowscope_fixture_gateway(SYS_getpid,0,0,0,0)==pid) ++count;
    return count;
}
extern "C" JNIEXPORT jlongArray JNICALL
Java_io_github_xiaotong6666_meowscope_secondary_SyscallProbe_sample(JNIEnv* env,jclass) {
    timespec value{};
    errno=91;
    long wrapper=syscall(SYS_getpid);
    long direct=meowscope_fixture_gateway(SYS_getpid,0,0,0,0);
    long invalid=meowscope_fixture_gateway(SYS_clock_gettime,0x7fffffff,reinterpret_cast<long>(&value),0,0);
    long cpu=meowscope_fixture_gateway(SYS_clock_gettime,CLOCK_PROCESS_CPUTIME_ID,reinterpret_cast<long>(&value),0,0);
    jlong values[]={wrapper,direct,invalid,cpu,errno,SYS_getpid,SYS_clock_gettime};
    auto out=env->NewLongArray(7); if(out) env->SetLongArrayRegion(out,0,7,values); return out;
}
