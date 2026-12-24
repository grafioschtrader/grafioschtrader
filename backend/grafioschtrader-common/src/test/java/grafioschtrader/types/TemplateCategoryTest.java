package grafioschtrader.types;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TemplateCategoryTest {

  @ParameterizedTest
  @EnumSource(TemplateCategory.class)
  @DisplayName("A stored category is read back as the same category")
  void storedValueIdentifiesTheCategory(TemplateCategory category) {
    assertEquals(category, TemplateCategory.getTemplateCategory(category.getValue()));
  }
}
