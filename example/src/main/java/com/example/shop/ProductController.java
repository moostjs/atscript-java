package com.example.shop;

import com.example.shop.models.Product;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtTableController;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/products")
class ProductController extends AtTableController<Product> {
  private final Rows<Product> products;

  ProductController(Database database) {
    super(Product.TYPE, database);
    this.products = Rows.of(Product.TYPE, database);
  }

  @PostMapping("/actions/restock")
  @AtAction(value = "restock", label = "Restock", prompt = "Add 10 of product $1?")
  void restock(@ActionId long id) {
    products.update(Map.of("id", id, "stock", Map.of("$inc", 10)));
  }
}
