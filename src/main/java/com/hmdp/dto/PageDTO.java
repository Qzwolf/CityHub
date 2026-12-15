package com.hmdp.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

@Data
@AllArgsConstructor
public class PageDTO<T> {
    private List<T> records;
    private long total;
    private long current;
    private long size;
    private boolean hasMore;
}
