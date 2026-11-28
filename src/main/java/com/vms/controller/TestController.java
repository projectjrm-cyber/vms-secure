package com.vms.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/test")
public class TestController {


    @GetMapping("/")
    public String home() {
        return "VMS Home";
    }

    @GetMapping("/name")
    public String test() {
        return "Visitor Management System Running ✅";
    }

}