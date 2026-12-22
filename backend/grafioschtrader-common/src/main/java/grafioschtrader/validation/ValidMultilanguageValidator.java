package grafioschtrader.validation;

import grafiosch.common.UiLanguages;
import grafiosch.entities.MultilanguageString;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

public class ValidMultilanguageValidator implements ConstraintValidator<ValidMultilanguage, MultilanguageString> {

  @Override
  public boolean isValid(MultilanguageString value, ConstraintValidatorContext context) {
    if (value == null || value.getMap() == null) {
      return true;
    }
    int languageCount = UiLanguages.codes().size();
    return value.getMap().size() == languageCount && value.getMap().entrySet().stream()
        .filter(
            x -> (UiLanguages.codes().contains(x.getKey())) && x.getValue() != null && x.getValue().trim().length() > 0)
        .count() == languageCount;
  }

}
