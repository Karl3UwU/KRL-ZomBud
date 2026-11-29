NAME=zbNative
ARCH=x86_64

CC=$(ARCH)-w64-mingw32-gcc
CFLAGS=-Wall -Wextra -Os -D_WIN32_WINNT=0x0A00
LDFLAGS=-shared -Wl,--gc-sections -Wl,--strip-all -nostdlib -Wl,--entry=DllMain

TARGET1=$(NAME).dll
SOURCES1=$(NAME).c
OBJECTS1=$(SOURCES1:.c=.o)
DEF1=$(NAME).def

# KRLLauncher.exe: the launcher's native stub (GUI subsystem, no console, no CRT). See krlLauncher.c.
TARGET2=KRLLauncher.exe
LDFLAGS2=-mwindows -municode -Wl,--gc-sections -Wl,--strip-all -nostdlib -Wl,--entry=krl_start

all: $(TARGET1) $(TARGET2)

$(TARGET2): krlLauncher.c
	$(CC) $(CFLAGS) -o $@ $< $(LDFLAGS2) -lkernel32 -luser32 -lshell32

$(TARGET1): $(OBJECTS1)
	$(CC) $(LDFLAGS) -o $@ $^ $(DEF1) -lkernel32 -luser32

%.o: %.c runtime_guard.h
	$(CC) $(CFLAGS) -c $<

clean:
	rm -f $(OBJECTS1) $(TARGET1) $(TARGET2)
