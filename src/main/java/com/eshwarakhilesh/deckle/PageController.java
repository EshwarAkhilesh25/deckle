package com.eshwarakhilesh.deckle;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** The addresses of the web app all lead to the same page, which decides what to show. */
@Controller
class PageController {
  @GetMapping({"/sign-in", "/register", "/handbook", "/documents/{id}"})
  String page() {
    return "forward:/index.html";
  }
}
