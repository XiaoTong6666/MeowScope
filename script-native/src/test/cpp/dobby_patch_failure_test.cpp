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

#include <dobby.h>
#include <cassert>
#include <cerrno>
#include <cstdint>
#include <cstring>
#include <sys/mman.h>
#include <unistd.h>
namespace {
uintptr_t denied=0;
bool denyWrite=false,denyRestore=false;
int (*backup)(int)=nullptr;
__attribute__((noinline)) int first(int value) { volatile int v=value; return v+4; }
__attribute__((noinline)) int second(int value) { volatile int v=value; return v+5; }
__attribute__((noinline)) int third(int value) { volatile int v=value; return v+6; }
int replaced(int value) { return backup(value)+100; }
}
extern "C" int __real_mprotect(void*,size_t,int);
extern "C" int __wrap_mprotect(void* start,size_t size,int protection) {
    const auto address=reinterpret_cast<uintptr_t>(start);
    if(denied>=address && denied-address<size && ((denyWrite && (protection&PROT_WRITE)) ||
            (denyRestore && protection==(PROT_READ|PROT_EXEC)))) { errno=EACCES; return -1; }
    return __real_mprotect(start,size,protection);
}
int main() {
    unsigned char before[32]; memcpy(before,reinterpret_cast<void*>(first),sizeof(before));
    denied=reinterpret_cast<uintptr_t>(first); denyWrite=true;
    const int refused=DobbyHook(reinterpret_cast<void*>(first),reinterpret_cast<dobby_dummy_func_t>(replaced),
        reinterpret_cast<dobby_dummy_func_t*>(&backup));
    assert(refused==-1 && first(7)==11 && !memcmp(before,reinterpret_cast<void*>(first),sizeof(before)));
    denyWrite=false;
    assert(DobbyHook(reinterpret_cast<void*>(second),reinterpret_cast<dobby_dummy_func_t>(replaced),
        reinterpret_cast<dobby_dummy_func_t*>(&backup))==0);
    assert(backup && second(7)==112);
    denied=reinterpret_cast<uintptr_t>(third); denyRestore=true;
    assert(DobbyHook(reinterpret_cast<void*>(third),reinterpret_cast<dobby_dummy_func_t>(replaced),
        reinterpret_cast<dobby_dummy_func_t*>(&backup))==DOBBY_CODE_PATCH_RESTORE_FAILED);
    assert(backup && third(7)==113); // Published code and its backup remain valid on restoration failure.
    denyRestore=false;
    auto page=static_cast<uintptr_t>(sysconf(_SC_PAGESIZE));
    assert(__real_mprotect(reinterpret_cast<void*>(denied & ~(page-1)),page,PROT_READ|PROT_EXEC)==0);
}
