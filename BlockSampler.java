package com.vyroki.mod4511;

/** Reads one block from the real world. Only this layer touches Minecraft's level. */
public interface BlockSampler {
    byte EMPTY = 0;
    byte SOLID = 1;
    byte UNKNOWN = 2;

    byte sample(int x, int y, int z);
}