@ A tiny program for nRF52840 boards with an Adafruit-style bootloader. Sent to the board as if it were
@ firmware, it erases every flash page between itself and the bootloader -- the old firmware and
@ everything it stored: settings, identity, contacts -- and then restarts the board into its bootloader
@ (serial-only mode, as when firmware is asked to enter it), ready for a fresh install.
@
@ It never touches the bootloader, the SoftDevice below it, or the pages above the bootloader. The upper
@ limit is the bootloader address the chip itself records (UICR), and anything implausible there means
@ nothing is erased. Any fault also ends in "restart into the bootloader".
@
@ The bootloader puts an application at 0x26000 (SoftDevice S140 v6) or 0x27000 (v7). This page is linked
@ to run at 0x27000 and the image sent is this page twice, so one copy is at 0x27000 either way:
@   loaded at 0x26000: vector table from the first copy, code from the second
@   loaded at 0x27000: both from the first copy; the second is erased with everything else
@ The code uses no address inside itself, so only the vector table depends on this.

        .syntax unified
        .cpu cortex-m4
        .thumb

        .equ    FIRST_PAGE,   0x00028000        @ the first page above this program in both placements
        .equ    HIGHEST_TOP,  0x000FE000        @ a bootloader cannot begin above this on a 1 MB chip
        .equ    PAGE,         0x1000

        .section .text
vectors:
        .word   0x20010000                      @ stack: inside the RAM of every nRF52840 (unused in practice)
        .word   start
        .word   leave                           @ NMI
        .word   leave                           @ HardFault
        .word   leave                           @ MemManage
        .word   leave                           @ BusFault
        .word   leave                           @ UsageFault
        .word   0, 0, 0, 0
        .word   ignore                          @ SVCall
        .word   ignore                          @ DebugMon
        .word   0
        .word   ignore                          @ PendSV
        .word   ignore                          @ SysTick
        .rept   48
        .word   ignore                          @ device interrupts: none are enabled
        .endr

        .thumb_func
start:
        ldr     r4, =0x4001E000                 @ NVMC, the flash controller
        ldr     r0, =0x10001014                 @ UICR: where the bootloader begins
        ldr     r6, [r0]                        @ r6 = first address that must NOT be erased
        ldr     r5, =FIRST_PAGE                 @ r5 = page being erased
        lsls    r0, r6, #20                     @ the bootloader address must be on a page boundary,
        bne     leave
        cmp     r6, r5                          @ above this program,
        bls     leave
        ldr     r0, =HIGHEST_TOP                @ and inside the chip
        cmp     r6, r0
        bhi     leave

        movs    r0, #2
        str     r0, [r4, #0x504]                @ CONFIG = erase enabled
        bl      wait
next:
        str     r5, [r4, #0x508]                @ ERASEPAGE = address of the page
        bl      wait
        add     r5, r5, #PAGE
        cmp     r5, r6
        blo     next
        movs    r0, #0
        str     r0, [r4, #0x504]                @ CONFIG = read only
        bl      wait

        .thumb_func
leave:
        ldr     r0, =0x40000000                 @ POWER
        movs    r1, #0x4E                       @ the bootloader's serial-only mode, not the one with a USB drive:
        str     r1, [r0, #0x51C]                @ a phone mounts the drive and complains when it then vanishes
        ldr     r0, =0xE000ED0C                 @ AIRCR
        ldr     r1, =0x05FA0004                 @ request a system reset
        str     r1, [r0]
hang:   b       hang

        .thumb_func
wait:
        ldr     r0, [r4, #0x400]                @ READY
        cmp     r0, #0
        beq     wait
        bx      lr

        .thumb_func
ignore:
        bx      lr

        .ltorg
